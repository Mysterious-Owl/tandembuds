using System;
using System.Collections.Generic;
using System.Reflection;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Markup;
using System.Windows.Media;
using Microsoft.Win32;

namespace TandemBuds
{
    /// <summary>The panel, also used without its controls as the small pop-up card.</summary>
    public class View
    {
        class CellView { public TextBlock Percent, Note; public Border Fill; }

        const double BarWidth = 60;
        const string Bud = "M5,0 A5,5 0 1 0 5,10 L6,10 L6,20 A2,2 0 0 0 10,20 L10,5 A5,5 0 0 0 5,0 Z";
        const string CaseShape = "M5,2 H21 A5,5 0 0 1 26,7 V17 A5,5 0 0 1 21,22 H5 A5,5 0 0 1 0,17 V7 A5,5 0 0 1 5,2 Z M0,9 H26 V10 H0 Z";

        public readonly Window Window;
        readonly CellView left, right, box;

        public View(bool compact)
        {
            using (var s = Assembly.GetExecutingAssembly().GetManifestResourceStream("Panel.xaml"))
                Window = (Window)XamlReader.Load(s);
            var grid = Get<Panel>("Cells");
            left = AddCell(grid, "Left", Bud, false);
            right = AddCell(grid, "Right", Bud, true);
            box = AddCell(grid, "Case", CaseShape, false);
            if (compact)
            {
                Get<UIElement>("Controls").Visibility = Visibility.Collapsed;
                Window.ShowActivated = false;
            }
            ApplyTheme();
        }

        public T Get<T>(string name) where T : class { return (T)Window.FindName(name); }

        public void ApplyTheme()
        {
            object v = Registry.GetValue(@"HKEY_CURRENT_USER\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize", "AppsUseLightTheme", 1);
            bool light = !(v is int) || (int)v != 0;
            Brush("Back", light ? "#F7F7F8" : "#242426");
            Brush("Tile", light ? "#E6E6EA" : "#3A3A3D");
            Brush("Track", light ? "#B4B4BA" : "#5A5A5F");
            Brush("Line", light ? "#D5D5DA" : "#444448");
            Brush("Text", light ? "#1C1C1E" : "#F5F5F7");
            Brush("Dim", light ? "#5F5F66" : "#ABABB2");
            Brush("Accent", "#0A7AFF");
            Brush("Good", "#30B350");
            Brush("Low", "#E5443A");
        }

        void Brush(string key, string color) { Window.Resources[key] = new BrushConverter().ConvertFromString(color); }

        public void ShowStatus(string title, string sub, PodStatus s)
        {
            Get<TextBlock>("Title").Text = title;
            Get<TextBlock>("Sub").Text = sub;
            if (s == null) s = new PodStatus();
            SetCell(left, "Left", s.Left, s.LeftInEar ? "In ear" : "");
            SetCell(right, "Right", s.Right, s.RightInEar ? "In ear" : "");
            SetCell(box, "Case", s.Case, s.CaseRemembered ? LastKnown(s.CaseSeenAt) : "");
        }

        /// <summary>The time if that was today, otherwise the date.</summary>
        public static string LastKnown(DateTime? at)
        {
            if (!at.HasValue) return "Last known";
            return "Last known\n" + (at.Value.Date == DateTime.Today ? at.Value.ToShortTimeString() : at.Value.ToString("d MMM"));
        }

        static void SetCell(CellView v, string name, Cell c, string note)
        {
            v.Percent.Text = c.Battery.HasValue ? c.Battery + "%" : "–";
            v.Note.Text = c.Charging ? "Charging" : note.Length > 0 ? note : " ";
            v.Fill.Width = BarWidth * (c.Battery ?? 0) / 100;
            v.Fill.SetResourceReference(Border.BackgroundProperty, c.Battery <= 20 && !c.Charging ? "Low" : "Good");
        }

        static CellView AddCell(Panel parent, string name, string shape, bool mirror)
        {
            var v = new CellView();
            var icon = new System.Windows.Shapes.Path { Data = Geometry.Parse(shape), Height = 26, Stretch = Stretch.Uniform, HorizontalAlignment = HorizontalAlignment.Center };
            icon.SetResourceReference(System.Windows.Shapes.Shape.FillProperty, "Text");
            if (mirror) { icon.RenderTransformOrigin = new Point(0.5, 0.5); icon.RenderTransform = new ScaleTransform(-1, 1); }

            v.Percent = Text(16, "Text"); v.Percent.FontWeight = FontWeights.SemiBold;
            v.Note = Text(11, "Dim");
            var label = Text(12, "Dim"); label.Text = name; label.Margin = new Thickness(0, 6, 0, 0);

            v.Fill = new Border { CornerRadius = new CornerRadius(2.5), HorizontalAlignment = HorizontalAlignment.Left };
            var track = new Border { Width = BarWidth, Height = 5, CornerRadius = new CornerRadius(2.5), Margin = new Thickness(0, 4, 0, 4), Child = v.Fill };
            track.SetResourceReference(Border.BackgroundProperty, "Track");

            var stack = new StackPanel();
            foreach (UIElement e in new UIElement[] { icon, label, v.Percent, track, v.Note }) stack.Children.Add(e);
            var tile = new Border { CornerRadius = new CornerRadius(10), Margin = new Thickness(4, 0, 4, 0), Padding = new Thickness(6, 12, 6, 8), Child = stack };
            tile.SetResourceReference(Border.BackgroundProperty, "Tile");
            parent.Children.Add(tile);
            return v;
        }

        static TextBlock Text(double size, string brush)
        {
            var t = new TextBlock { FontSize = size, HorizontalAlignment = HorizontalAlignment.Center, TextAlignment = TextAlignment.Center };
            t.SetResourceReference(TextBlock.ForegroundProperty, brush);
            return t;
        }

        public void ShowByTray()
        {
            ApplyTheme();
            Window.Show();
            Window.UpdateLayout();
            Rect a = SystemParameters.WorkArea;
            Window.Left = a.Right - Window.ActualWidth;
            Window.Top = a.Bottom - Window.ActualHeight;
        }
    }
}
