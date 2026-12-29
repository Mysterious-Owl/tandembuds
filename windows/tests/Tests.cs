using System;
using System.IO;
using System.Threading;
using System.Windows;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using TandemBuds;

/// <summary>No arguments: logic tests. "probe": live readout. "connect" / "disconnect": drive the real AirPods. "media": pause and resume what is playing. "output": make the AirPods the default. "ask release": ask the phone to let go. "serve": print what the phone asks. "render DIR": save UI images.</summary>
static class Tests
{
    static int failed;
    static void Check(string name, object expected, object actual)
    {
        bool ok = Equals(expected, actual);
        if (!ok) failed++;
        Console.WriteLine((ok ? "ok    " : "FAIL  ") + name + (ok ? "" : ": expected " + expected + ", got " + actual));
    }

    static byte[] Packet(byte flags, byte battery, byte box, byte lid)
    {
        var d = new byte[27];
        new byte[] { 0x07, 0x19, 0x01, 0x36, 0x20, flags, battery, box, lid, 0x00, 0x04 }.CopyTo(d, 0);
        return d;
    }

    [STAThread]
    static int Main(string[] a)
    {
        if (a.Length == 0) { Logic(); return failed; }
        if (a[0] == "render") { Render(a[1]); return 0; }
        if (a[0] == "ask") { Console.WriteLine("phone answered: " + Link.Ask(a[1])); return 0; }
        if (a[0] == "serve")
        {
            var link = new Link(c => { Console.WriteLine("got " + c); return true; });
            link.Start();
            Console.WriteLine("listening for 50s");
            Thread.Sleep(50000);
            link.Stop();
            return 0;
        }
        var audio = new Audio();
        Print(audio.Read());
        if (a[0] == "probe")
        {
            var sc = new Scanner { Model = audio.Read().Model };
            sc.Received += s => Console.WriteLine("L " + s.Left.Battery + " R " + s.Right.Battery + " case " + s.Case.Battery + " inEar " + s.LeftInEar + "/" + s.RightInEar + " caseOpen " + s.CaseOpen);
            sc.EnsureRunning();
            Thread.Sleep(8000);
            sc.Stop();
            return 0;
        }
        if (a[0] == "media")
        {
            var m = new Media();
            Console.WriteLine("paused apps: " + m.Pause());
            Thread.Sleep(1500);
            m.Resume();
            Console.WriteLine("resumed");
            return 0;
        }
        if (a[0] == "output") { audio.MakeDefaultOutput(); Print(audio.Read()); return 0; }
        bool want = a[0] == "connect";
        audio.SetConnected(want);
        for (int i = 0; i < 30; i++)
        {
            Thread.Sleep(500);
            if (audio.Read().Connected == want) { Console.WriteLine(a[0] + " done after " + (i + 1) * 0.5 + "s"); return 0; }
        }
        Console.WriteLine(a[0] + " did not finish in 15s");
        return 1;
    }

    static void Print(AudioState s)
    {
        Console.WriteLine("paired " + s.Paired + ", connected " + s.Connected + ", name " + s.Name + ", model " + s.Model.ToString("X4") + ", default " + s.IsDefaultOutput + ", volume " + s.Volume);
    }

    static void Logic()
    {
        // Captured from real AirPods: out of the case, not worn.
        PodStatus s = PodStatus.Parse(Packet(0x01, 0x99, 0x8F, 0x11));
        Check("captured model", 0x2036, s.Model);
        Check("captured left", 90, s.Left.Battery);
        Check("captured case unknown", null, s.Case.Battery);
        Check("captured in ear", 0, s.InEarCount);
        Check("captured case not open", false, s.CaseOpen);

        s = PodStatus.Parse(Packet(0x22, 0x58, 0x10, 0)); // left broadcasting
        Check("left is current", 80, s.Left.Battery);
        Check("right is other", 50, s.Right.Battery);
        Check("left charging", true, s.Left.Charging);
        Check("left worn", true, s.LeftInEar && !s.RightInEar);
        s = PodStatus.Parse(Packet(0x02, 0x58, 0x10, 0)); // right broadcasting
        Check("right is current", 80, s.Right.Battery);
        Check("right worn", true, s.RightInEar && !s.LeftInEar);

        Check("lid open", true, PodStatus.Parse(Packet(0x55, 0xAA, 0x37, 0x01)).CaseOpen);
        Check("lid closed", false, PodStatus.Parse(Packet(0x55, 0xAA, 0x37, 0x09)).CaseOpen);
        Check("short packet", null, PodStatus.Parse(new byte[] { 7, 25, 1 }));
        Check("null packet", null, PodStatus.Parse(null));

        var t = new DateTime(2026, 1, 1);
        var e = new EarTracker();
        Check("first reading", EarTracker.Action.None, e.Update(2, t));
        Check("take one out", EarTracker.Action.Pause, e.Update(1, t));
        Check("take both out", EarTracker.Action.Pause, e.Update(0, t));
        Check("one back", EarTracker.Action.None, e.Update(1, t));
        Check("both back", EarTracker.Action.Resume, e.Update(2, t));
        e.Update(1, t);
        Check("back much later", EarTracker.Action.None, e.Update(2, t.AddMinutes(10)));

        var b = new LowBatteryTracker();
        Check("30% quiet", false, b.Update("L", new Cell { Battery = 30 }));
        Check("20% warns", true, b.Update("L", new Cell { Battery = 20 }));
        Check("20% once", false, b.Update("L", new Cell { Battery = 20 }));
        Check("10% warns", true, b.Update("L", new Cell { Battery = 10 }));
        Check("charging quiet", false, b.Update("L", new Cell { Battery = 10, Charging = true }));
        Check("last known today", "Last known\n" + DateTime.Today.ToShortTimeString(), View.LastKnown(DateTime.Today));
        Check("last known before", "Last known\n5 Jan", View.LastKnown(new DateTime(2020, 1, 5)));
        Check("describe shortcut", "Ctrl+Alt+A", Hotkeys.Describe(ModifierKeys.Control | ModifierKeys.Alt, Key.A));
        Check("Shift is not enough", null, Hotkeys.Describe(ModifierKeys.Shift, Key.A));
        Check("Ctrl still held", null, Hotkeys.Describe(ModifierKeys.Control, Key.LeftCtrl));
        Check("bad shortcut", null, Hotkeys.Parse("Ctrl+Nonsense"));
        foreach (Key k in new[] { Key.A, Key.D5, Key.F9, Key.Up, Key.OemComma, Key.Space, Key.NumPad3 })
        {
            string text = Hotkeys.Describe(ModifierKeys.Control | ModifierKeys.Windows, k);
            KeyGesture g = text == null ? null : Hotkeys.Parse(text);
            Check("reads back " + text, k, g == null ? Key.None : g.Key);
        }
        using (var keys = new Hotkeys())
        using (var others = new Hotkeys())
        {
            Check("register", true, keys.Set("a", "Ctrl+Alt+Shift+F11"));
            Check("taken by another", false, others.Set("a", "Ctrl+Alt+Shift+F11"));
            keys.Set("a", "");
            Check("free again", true, others.Set("a", "Ctrl+Alt+Shift+F11"));
        }
        Console.WriteLine(failed == 0 ? "All passed" : failed + " failed");
    }

    static void Render(string dir)
    {
        foreach (bool compact in new[] { false, true })
        {
            var v = new View(compact);
            v.ShowStatus("AirPods", "AirPods 5 · Connected", new PodStatus
            {
                Left = new Cell { Battery = 90 }, Right = new Cell { Battery = 20 }, Case = new Cell { Battery = 60 }, CaseRemembered = true, CaseSeenAt = DateTime.Today.AddHours(9.5), LeftInEar = true
            });
            v.Get<System.Windows.Controls.Slider>("Volume").Value = 54;
            v.Get<System.Windows.Controls.Button>("KeyConnect").Content = "Ctrl+Alt+A";
            v.Get<System.Windows.Controls.Button>("KeyBattery").Content = "Ctrl+Alt+B";
            v.Window.Left = -5000; v.Window.ShowActivated = false; v.Window.Show(); v.Window.UpdateLayout();
            var bmp = new RenderTargetBitmap((int)(v.Window.ActualWidth * 2), (int)(v.Window.ActualHeight * 2), 192, 192, PixelFormats.Pbgra32);
            bmp.Render(v.Window);
            var enc = new PngBitmapEncoder();
            enc.Frames.Add(BitmapFrame.Create(bmp));
            using (var f = File.Create(Path.Combine(dir, compact ? "card.png" : "panel.png"))) enc.Save(f);
            v.Window.Close();
        }
    }
}
