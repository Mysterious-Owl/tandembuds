using System;
using System.Collections.Generic;
using System.IO;
using Microsoft.Win32;

namespace TandemBuds
{
    /// <summary>On/off options stored in %APPDATA%\TandemBuds\settings.txt.</summary>
    public class Settings
    {
        const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
        static readonly string FilePath = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "TandemBuds", "settings.txt");

        readonly Dictionary<string, bool> values = new Dictionary<string, bool>
        {
            { "AutoPause", true }, { "Popups", true }, { "AutoSwitch", false }, { "LaptopMic", false }
        };

        /// <summary>Keyboard shortcuts by name. Empty means off.</summary>
        readonly Dictionary<string, string> shortcuts = new Dictionary<string, string>
        {
            { "KeyConnect", "Ctrl+Alt+A" }, { "KeyBattery", "Ctrl+Alt+B" }
        };

        public string Shortcut(string name) { lock (values) return shortcuts[name]; }
        public void SetShortcut(string name, string value) { lock (values) { shortcuts[name] = value; Save(); } }

        public Settings()
        {
            if (!File.Exists(FilePath)) return;
            foreach (string line in File.ReadAllLines(FilePath))
            {
                string[] p = line.Split('=');
                bool v;
                int n;
                if (p.Length == 2 && p[0] == "LastCase" && int.TryParse(p[1], out n)) lastCase = n;
                long ticks;
                if (p.Length == 2 && p[0] == "LastCaseAt" && long.TryParse(p[1], out ticks) && ticks > 0 && ticks < DateTime.MaxValue.Ticks) LastCaseAt = new DateTime(ticks);
                if (p.Length == 2 && shortcuts.ContainsKey(p[0])) shortcuts[p[0]] = p[1];
                if (p.Length == 2 && values.ContainsKey(p[0]) && bool.TryParse(p[1], out v)) values[p[0]] = v;
            }
        }

        int? lastCase;

        /// <summary>The last battery level the case reported.</summary>
        public int? LastCase
        {
            get { return lastCase; }
            set
            {
                if (lastCase == value && DateTime.Now - LastCaseAt < TimeSpan.FromMinutes(1)) return;
                lock (values) { lastCase = value; LastCaseAt = DateTime.Now; Save(); }
            }
        }

        /// <summary>When the case last reported, or null if not known.</summary>
        public DateTime? LastCaseAt { get; private set; }

        void Save()
        {
            var lines = new List<string>();
            foreach (var kv in values) lines.Add(kv.Key + "=" + kv.Value);
            foreach (var kv in shortcuts) lines.Add(kv.Key + "=" + kv.Value);
            if (lastCase.HasValue) lines.Add("LastCase=" + lastCase);
            if (LastCaseAt.HasValue) lines.Add("LastCaseAt=" + LastCaseAt.Value.Ticks);
            Directory.CreateDirectory(Path.GetDirectoryName(FilePath));
            File.WriteAllLines(FilePath, lines);
        }

        public bool this[string name]
        {
            get { lock (values) return values[name]; }
            set
            {
                lock (values)
                {
                    values[name] = value;
                    Save();
                }
            }
        }

        public static bool StartWithWindows
        {
            get { using (var k = Registry.CurrentUser.OpenSubKey(RunKey)) return k != null && k.GetValue("TandemBuds") != null; }
            set
            {
                using (var k = Registry.CurrentUser.CreateSubKey(RunKey))
                    if (value) k.SetValue("TandemBuds", "\"" + System.Reflection.Assembly.GetExecutingAssembly().Location + "\"");
                    else k.DeleteValue("TandemBuds", false);
            }
        }
    }
}
