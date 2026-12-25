using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Windows.Input;
using System.Windows.Interop;

namespace TandemBuds
{
    /// <summary>Keyboard shortcuts that work in every app. Use on the UI thread.</summary>
    public class Hotkeys : IDisposable
    {
        const int WM_HOTKEY = 0x312;
        const uint NoRepeat = 0x4000;
        static readonly KeyGestureConverter Converter = new KeyGestureConverter();

        readonly HwndSource window;
        readonly List<string> names = new List<string>();

        /// <summary>Raised with the name given to Set.</summary>
        public event Action<string> Pressed;

        public Hotkeys()
        {
            // -3 is a window that only receives messages.
            window = new HwndSource(new HwndSourceParameters("TandemBuds shortcuts") { ParentWindow = new IntPtr(-3), WindowStyle = 0 });
            window.AddHook(OnMessage);
        }

        /// <summary>Replaces the shortcut called name. An empty one turns it off.</summary>
        /// <returns>False if the shortcut is not valid or another app has it.</returns>
        public bool Set(string name, string shortcut)
        {
            if (!names.Contains(name)) names.Add(name);
            int id = names.IndexOf(name) + 1;
            UnregisterHotKey(window.Handle, id);
            if (string.IsNullOrEmpty(shortcut)) return true;
            KeyGesture g = Parse(shortcut);
            // ModifierKeys uses the same numbers as Windows.
            return g != null && RegisterHotKey(window.Handle, id, (uint)g.Modifiers | NoRepeat, (uint)KeyInterop.VirtualKeyFromKey(g.Key));
        }

        public static KeyGesture Parse(string shortcut)
        {
            try { return Converter.ConvertFromInvariantString(shortcut) as KeyGesture; }
            catch (Exception) { return null; }
        }

        /// <summary>The text for a pressed key, or null if it needs more: Shift alone would take over normal typing.</summary>
        public static string Describe(ModifierKeys modifiers, Key key)
        {
            if ((modifiers & ~ModifierKeys.Shift) == 0 || key == Key.None) return null;
            if (key >= Key.LeftShift && key <= Key.RightAlt || key == Key.LWin || key == Key.RWin) return null;
            try { return Converter.ConvertToInvariantString(new KeyGesture(key, modifiers)); }
            catch (NotSupportedException) { return null; }
        }

        IntPtr OnMessage(IntPtr hwnd, int msg, IntPtr w, IntPtr l, ref bool handled)
        {
            int i = (int)w - 1;
            if (msg == WM_HOTKEY && i >= 0 && i < names.Count && Pressed != null) Pressed(names[i]);
            return IntPtr.Zero;
        }

        public void Dispose()
        {
            for (int i = 0; i < names.Count; i++) UnregisterHotKey(window.Handle, i + 1);
            window.Dispose();
        }

        [DllImport("user32.dll")] static extern bool RegisterHotKey(IntPtr window, int id, uint modifiers, uint key);
        [DllImport("user32.dll")] static extern bool UnregisterHotKey(IntPtr window, int id);
    }
}
