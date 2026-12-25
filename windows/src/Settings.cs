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

        public Settings()
        {
            if (!File.Exists(FilePath)) return;
            foreach (string line in File.ReadAllLines(FilePath))
            {
                string[] p = line.Split('=');
                bool v;
                if (p.Length == 2 && values.ContainsKey(p[0]) && bool.TryParse(p[1], out v)) values[p[0]] = v;
            }
        }

        public bool this[string name]
        {
            get { lock (values) return values[name]; }
            set
            {
                lock (values)
                {
                    values[name] = value;
                    var lines = new List<string>();
                    foreach (var kv in values) lines.Add(kv.Key + "=" + kv.Value);
                    Directory.CreateDirectory(Path.GetDirectoryName(FilePath));
                    File.WriteAllLines(FilePath, lines);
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
