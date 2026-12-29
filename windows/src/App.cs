using System;
using System.Collections.Concurrent;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Threading;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Threading;
using Forms = System.Windows.Forms;

namespace TandemBuds
{
    public class App : Application
    {
        static readonly TimeSpan FreshFor = TimeSpan.FromSeconds(30);

        readonly Settings settings = new Settings();
        readonly Scanner scanner = new Scanner();
        readonly EarTracker ears = new EarTracker();
        readonly LowBatteryTracker lowBattery = new LowBatteryTracker();
        readonly BlockingCollection<Action> jobs = new BlockingCollection<Action>();
        readonly DispatcherTimer cardTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(6) };

        // Used only on the worker thread.
        Audio audio;
        Media media;
        Link link;
        bool linkStarted;

        // Used only on the UI thread.
        View panel, card;
        Hotkeys hotkeys;
        string recording; // The shortcut being changed.
        Forms.NotifyIcon tray;
        AudioState state = new AudioState();
        PodStatus pods;
        DateTime podsAt, hiddenAt, busyUntil, volumeTouchedAt;
        string error;
        volatile bool connected;
        int request; // Raised by every connect or disconnect, so older retries know to stop.
        bool updating, firstRead = true, wantConnected;

        [STAThread]
        public static void Main()
        {
            bool first;
            using (var show = new EventWaitHandle(false, EventResetMode.AutoReset, "TandemBuds.Show", out first))
            {
                if (!first) { show.Set(); return; }
                var app = new App { ShutdownMode = ShutdownMode.OnExplicitShutdown };
                ThreadPool.RegisterWaitForSingleObject(show, delegate { app.Dispatcher.BeginInvoke((Action)app.OpenPanel); }, null, -1, false);
                app.Run();
            }
        }

        protected override void OnStartup(StartupEventArgs e)
        {
            base.OnStartup(e);
            panel = new View(false);
            card = new View(true);
            WirePanel();
            hotkeys = new Hotkeys();
            hotkeys.Pressed += OnShortcut;
            foreach (string name in ShortcutNames)
            {
                string key = name;
                panel.Get<Button>(key).Click += delegate { StopRecording(); Record(key); };
                ApplyShortcut(key);
            }
            cardTimer.Tick += delegate { cardTimer.Stop(); card.Window.Hide(); };
            card.Window.MouseLeftButtonUp += delegate { card.Window.Hide(); OpenPanel(); };

            tray = new Forms.NotifyIcon { Icon = DrawIcon(), Visible = true, Text = "TandemBuds" };
            tray.MouseUp += delegate
            {
                // Clicking the icon first takes focus from the panel, which hides it.
                if ((DateTime.UtcNow - hiddenAt).TotalMilliseconds > 300) OpenPanel();
            };

            scanner.Received += s => Dispatcher.BeginInvoke((Action)(() => OnPods(s)));
            new Thread(Work) { IsBackground = true, Name = "TandemBuds worker" }.Start();
            Refresh();
        }

        protected override void OnExit(ExitEventArgs e)
        {
            scanner.Stop();
            if (tray != null) tray.Dispose();
            if (hotkeys != null) hotkeys.Dispose();
            base.OnExit(e);
        }

        void WirePanel()
        {
            panel.Window.Deactivated += delegate { HidePanel(); };
            panel.Window.PreviewKeyDown += (s, e) =>
            {
                if (recording != null) { e.Handled = true; OnRecordedKey(e.Key == Key.System ? e.SystemKey : e.Key); }
                else if (e.Key == Key.Escape) HidePanel();
            };
            panel.Window.Closing += (s, e) => { e.Cancel = true; HidePanel(); };

            foreach (string name in new[] { "AutoPause", "AutoSwitch", "LaptopMic", "Popups" })
            {
                string key = name;
                var box = panel.Get<CheckBox>(key);
                box.IsChecked = settings[key];
                box.Click += delegate { settings[key] = box.IsChecked == true; };
            }
            var startup = panel.Get<CheckBox>("Startup");
            startup.IsChecked = Settings.StartWithWindows;
            startup.Click += delegate { Settings.StartWithWindows = startup.IsChecked == true; };

            var volume = panel.Get<Slider>("Volume");
            volume.ValueChanged += delegate
            {
                panel.Get<TextBlock>("VolumeText").Text = Math.Round(volume.Value) + "%";
                if (updating) return;
                volumeTouchedAt = DateTime.UtcNow;
                float v = (float)volume.Value / 100;
                jobs.Add(() => audio.SetVolume(v));
            };
            panel.Get<Button>("Connect").Click += delegate { ToggleConnection(); };
            panel.Get<Button>("UseOutput").Click += delegate { error = null; jobs.Add(() => audio.MakeDefaultOutput()); };
            panel.Get<Button>("SoundSettings").Click += delegate { Process.Start("ms-settings:sound"); };
            panel.Get<Button>("Quit").Click += delegate { Shutdown(); };
        }

        void ToggleConnection()
        {
            bool connect = !state.Connected;
            int mine = Interlocked.Increment(ref request);
            StartConnecting(connect);
            jobs.Add(() => audio.SetConnected(connect));
            // If a phone has them, ask it to let go, then try once more.
            if (connect) ThreadPool.QueueUserWorkItem(delegate
            {
                try { if (Link.Ask("release")) { Thread.Sleep(700); jobs.Add(() => ConnectIfNeeded(mine)); } }
                catch (Exception) { /* Bluetooth is off; the first attempt reports that. */ }
            });
        }

        // ---- keyboard shortcuts ----

        static readonly string[] ShortcutNames = { "KeyConnect", "KeyBattery" };

        void OnShortcut(string name)
        {
            bool busy = DateTime.UtcNow < busyUntil;
            if (name == "KeyConnect" && state.Paired && !busy) { ToggleConnection(); busy = true; }
            ShowCard(!state.Paired ? "Not paired with this laptop"
                : busy ? (wantConnected ? "Connecting…" : "Disconnecting…")
                : state.Connected ? "Connected" : "Not connected", true);
        }

        void Record(string name)
        {
            recording = name;
            // Lets the current shortcuts be pressed here too.
            foreach (string n in ShortcutNames) hotkeys.Set(n, null);
            panel.Get<Button>(name).Content = "Press keys…";
            panel.Get<TextBlock>("KeyHint").Text = "Use Ctrl, Alt or Win with another key. Backspace turns it off, Esc cancels.";
        }

        void OnRecordedKey(Key key)
        {
            string name = recording;
            if (key == Key.Escape) { StopRecording(); return; }
            string shortcut = Keyboard.Modifiers == ModifierKeys.None && (key == Key.Back || key == Key.Delete) ? "" : Hotkeys.Describe(Keyboard.Modifiers, key);
            if (shortcut == null) return;
            foreach (string other in ShortcutNames)
                if (other != name && shortcut.Length > 0 && settings.Shortcut(other) == shortcut) { panel.Get<TextBlock>("KeyHint").Text = shortcut + " is already one of these shortcuts."; return; }
            if (!hotkeys.Set(name, shortcut)) { panel.Get<TextBlock>("KeyHint").Text = "Another app uses " + shortcut + ". Try a different one."; return; }
            settings.SetShortcut(name, shortcut);
            StopRecording();
        }

        void StopRecording()
        {
            if (recording == null) return;
            recording = null;
            panel.Get<TextBlock>("KeyHint").Text = "Click a shortcut to change it.";
            foreach (string n in ShortcutNames) ApplyShortcut(n);
        }

        void ApplyShortcut(string name)
        {
            string shortcut = settings.Shortcut(name);
            bool ok = hotkeys.Set(name, shortcut);
            panel.Get<Button>(name).Content = shortcut.Length == 0 ? "Off" : ok ? shortcut : shortcut + " (taken)";
        }

        void OpenPanel()
        {
            card.Window.Hide();
            Refresh();
            panel.ShowByTray();
            panel.Window.Activate();
        }

        void HidePanel()
        {
            StopRecording();
            if (!panel.Window.IsVisible) return;
            hiddenAt = DateTime.UtcNow;
            panel.Window.Hide();
        }

        // ---- worker thread: everything that can block ----

        void Work()
        {
            while (true)
            {
                try
                {
                    if (audio == null) { audio = new Audio(); media = new Media(); link = new Link(OnPhone); }
                    Action job;
                    if (jobs.TryTake(out job, 1500)) job();
                    AudioState s = audio.Read();
                    if (s.Connected && settings["LaptopMic"]) audio.KeepMicOffAirPods();
                    scanner.Model = s.Model;
                    Dispatcher.BeginInvoke((Action)(() => OnAudio(s)));
                }
                catch (Exception ex)
                {
                    string m = ex.Message;
                    Dispatcher.BeginInvoke((Action)(() => { error = m; busyUntil = DateTime.MinValue; Refresh(); }));
                    Thread.Sleep(500);
                }
                try
                {
                    if (scanner.EnsureRunning()) linkStarted = false;
                    if (!linkStarted) { link.Start(); linkStarted = true; }
                }
                catch (Exception) { /* Bluetooth is off; the next pass tries again. */ }
            }
        }

        /// <summary>Runs a command from the phone, on a Bluetooth thread.</summary>
        bool OnPhone(string command)
        {
            if (command == "release")
            {
                Interlocked.Increment(ref request);
                using (var done = new ManualResetEvent(false))
                {
                    jobs.Add(() => { try { if (audio.Read().Connected) audio.SetConnected(false); } finally { done.Set(); } });
                    return done.WaitOne(4000);
                }
            }
            if (command != "take") return false;
            int mine = Interlocked.Increment(ref request);
            Dispatcher.BeginInvoke((Action)(() => StartConnecting(true)));
            ThreadPool.QueueUserWorkItem(delegate
            {
                // The phone lets go right after our answer. Try again in case the first attempt was too early.
                for (int i = 0; i < 4; i++)
                {
                    Thread.Sleep(i == 0 ? 300 : 3000);
                    if (connected || mine != request) return;
                    jobs.Add(() => ConnectIfNeeded(mine));
                }
            });
            return true;
        }

        void ConnectIfNeeded(int mine) { if (mine == request && !audio.Read().Connected) audio.SetConnected(true); }

        // ---- UI thread ----

        void StartConnecting(bool connect)
        {
            wantConnected = connect;
            error = null;
            busyUntil = DateTime.UtcNow.AddSeconds(12);
            Refresh();
        }

        void OnAudio(AudioState s)
        {
            bool justConnected = s.Connected && !state.Connected && !firstRead;
            if (s.Connected != state.Connected) { ears.Reset(); error = null; }
            if (s.Connected == wantConnected) busyUntil = DateTime.MinValue;
            state = s;
            connected = s.Connected;
            firstRead = false;
            if (justConnected)
            {
                if (settings["AutoSwitch"]) jobs.Add(() => audio.MakeDefaultOutput());
                ShowCard("Connected");
            }
            Refresh();
        }

        void OnPods(PodStatus s)
        {
            bool wasOpen = pods != null && Fresh && pods.CaseOpen;
            // The case only reports while a bud is inside, so keep its last known level.
            if (s.Case.Battery.HasValue) settings.LastCase = s.Case.Battery;
            else if (settings.LastCase.HasValue) { s.Case.Battery = settings.LastCase; s.CaseRemembered = true; s.CaseSeenAt = settings.LastCaseAt; }
            pods = s;
            podsAt = DateTime.UtcNow;

            if (state.Connected)
            {
                EarTracker.Action a = ears.Update(s.InEarCount, podsAt);
                if (settings["AutoPause"])
                {
                    if (a == EarTracker.Action.Pause) jobs.Add(() => media.Pause());
                    if (a == EarTracker.Action.Resume) jobs.Add(() => media.Resume());
                }
            }
            bool low = lowBattery.Update("Left", s.Left) | lowBattery.Update("Right", s.Right);
            if (low) ShowCard("Battery is low");
            else if (s.CaseOpen && !wasOpen) ShowCard(state.Connected ? "Connected" : "Nearby");
            Refresh();
        }

        bool Fresh { get { return DateTime.UtcNow - podsAt < FreshFor; } }

        void ShowCard(string message, bool asked = false)
        {
            if (!settings["Popups"] && !asked || panel.Window.IsVisible) return;
            card.ShowStatus(state.Name, message, pods);
            card.ShowByTray();
            cardTimer.Stop();
            cardTimer.Start();
        }

        void Refresh()
        {
            bool busy = DateTime.UtcNow < busyUntil;
            string status = !state.Paired ? (firstRead ? "Looking for AirPods…" : "Pair your AirPods in Windows Bluetooth settings first.")
                : busy ? (wantConnected ? "Connecting…" : "Disconnecting…")
                : state.Connected ? "Connected" : "Not connected";
            string sub = state.Paired ? PodStatus.ModelName(state.Model) + " · " + status : status;
            if (state.Paired && pods == null) sub += "\nWaiting for battery info. Take them out or open the case.";
            else if (state.Paired && !Fresh) sub += "\nBattery last seen at " + podsAt.ToLocalTime().ToShortTimeString();
            if (error != null) sub += "\n" + error;
            panel.ShowStatus(state.Name, sub, pods);

            var connect = panel.Get<Button>("Connect");
            connect.Content = state.Connected ? "Disconnect" : "Connect";
            connect.IsEnabled = state.Paired && !busy;
            var use = panel.Get<Button>("UseOutput");
            use.Content = state.IsDefaultOutput ? "Sound is here" : "Use for sound";
            use.IsEnabled = state.Connected && !state.IsDefaultOutput;
            panel.Get<UIElement>("VolumeRow").IsEnabled = state.Connected;
            if (state.Connected && (DateTime.UtcNow - volumeTouchedAt).TotalSeconds > 3)
            {
                updating = true;
                panel.Get<Slider>("Volume").Value = Math.Round(state.Volume * 100);
                updating = false;
            }

            string tip = state.Name + ": " + status;
            if (pods != null && Fresh) tip += "\nL " + Percent(pods.Left) + "  R " + Percent(pods.Right) + "  Case " + Percent(pods.Case);
            tray.Text = tip.Length > 63 ? tip.Substring(0, 63) : tip;
        }

        static string Percent(Cell c) { return c.Battery.HasValue ? c.Battery + "%" : "–"; }

        static Icon DrawIcon()
        {
            using (var bmp = new Bitmap(32, 32))
            using (Graphics g = Graphics.FromImage(bmp))
            using (var body = new Pen(Color.White, 5) { StartCap = LineCap.Round, EndCap = LineCap.Round })
            using (var edge = new Pen(Color.FromArgb(90, 90, 95), 8) { StartCap = LineCap.Round, EndCap = LineCap.Round })
            {
                g.SmoothingMode = SmoothingMode.AntiAlias;
                g.FillEllipse(Brushes.DimGray, 1, 2, 14, 14); g.FillEllipse(Brushes.DimGray, 17, 2, 14, 14);
                g.DrawLine(edge, 11, 9, 11, 26); g.DrawLine(edge, 21, 9, 21, 26);
                g.FillEllipse(Brushes.White, 2.5f, 3.5f, 11, 11); g.FillEllipse(Brushes.White, 18.5f, 3.5f, 11, 11);
                g.DrawLine(body, 11, 9, 11, 26); g.DrawLine(body, 21, 9, 21, 26);
                return Icon.FromHandle(bmp.GetHicon());
            }
        }
    }
}
