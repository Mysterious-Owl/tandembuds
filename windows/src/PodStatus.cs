using System;
using System.Collections.Generic;

namespace TandemBuds
{
    /// <summary>One bud or the case. Battery is null when the AirPods did not report it.</summary>
    public struct Cell
    {
        public int? Battery;
        public bool Charging;
    }

    /// <summary>Decoded Apple "proximity pairing" broadcast (manufacturer 0x004C, type 0x07).
    /// The format is not documented by Apple; offsets come from community reverse engineering.</summary>
    public class PodStatus
    {
        public int Model;
        public Cell Left, Right, Case;
        public bool LeftInEar, RightInEar;
        public bool CaseOpen;
        /// <summary>The case level is remembered from earlier, because no bud is in the case now.</summary>
        public bool CaseRemembered;
        public DateTime? CaseSeenAt;

        public int InEarCount { get { return (LeftInEar ? 1 : 0) + (RightInEar ? 1 : 0); } }

        /// <param name="d">Manufacturer data without the company ID.</param>
        public static PodStatus Parse(byte[] d)
        {
            if (d == null || d.Length != 27 || d[0] != 0x07 || d[1] != 25 || d[2] != 0x01) return null;

            int flags = d[5];
            // The broadcasting bud describes itself as "current" and its twin as "other".
            bool currentIsLeft = (flags & 0x20) != 0;
            bool currentInEar = (flags & 0x02) != 0, otherInEar = (flags & 0x08) != 0;
            bool anyInCase = (flags & 0x14) != 0;

            Cell current = MakeCell(d[6] & 0x0F, (d[7] & 0x10) != 0);
            Cell other = MakeCell(d[6] >> 4, (d[7] & 0x20) != 0);

            var s = new PodStatus();
            s.Model = d[3] | (d[4] << 8);
            s.Case = MakeCell(d[7] & 0x0F, (d[7] & 0x40) != 0);
            s.Left = currentIsLeft ? current : other;
            s.Right = currentIsLeft ? other : current;
            s.LeftInEar = currentIsLeft ? currentInEar : otherInEar;
            s.RightInEar = currentIsLeft ? otherInEar : currentInEar;
            // The lid bit only means something while the case is actually reporting.
            s.CaseOpen = anyInCase && s.Case.Battery.HasValue && (d[8] & 0x08) == 0;
            return s;
        }

        static Cell MakeCell(int nibble, bool charging)
        {
            var c = new Cell();
            if (nibble <= 10) { c.Battery = nibble * 10; c.Charging = charging; }
            return c;
        }

        static readonly Dictionary<int, string> Names = new Dictionary<int, string>
        {
            { 0x2002, "AirPods" }, { 0x200F, "AirPods 2" }, { 0x2013, "AirPods 3" },
            { 0x2019, "AirPods 4" }, { 0x201B, "AirPods 4 (ANC)" },
            { 0x2030, "AirPods 5" }, { 0x2036, "AirPods 5" },
            { 0x200E, "AirPods Pro" }, { 0x2014, "AirPods Pro 2" }, { 0x2024, "AirPods Pro 2" },
            { 0x2027, "AirPods Pro 3" }, { 0x200A, "AirPods Max" }, { 0x201F, "AirPods Max" }
        };

        public static string ModelName(int model)
        {
            string n;
            return Names.TryGetValue(model, out n) ? n : "Apple headphones";
        }
    }

    /// <summary>Decides when to pause and resume from changes in how many buds are worn.</summary>
    public class EarTracker
    {
        public enum Action { None, Pause, Resume }
        int? last;
        int wornBeforePause;
        DateTime pausedAt;
        bool paused;

        public Action Update(int inEar, DateTime now)
        {
            int? before = last;
            last = inEar;
            if (before == null || before == inEar) return Action.None;
            if (inEar < before)
            {
                if (!paused) wornBeforePause = before.Value;
                paused = true;
                pausedAt = now;
                return Action.Pause;
            }
            if (paused && inEar >= wornBeforePause)
            {
                paused = false;
                if (now - pausedAt < TimeSpan.FromMinutes(5)) return Action.Resume;
            }
            return Action.None;
        }

        public void Reset() { last = null; paused = false; }
    }

    /// <summary>Raises one warning at 20% and one at 10% per discharge, for each bud.</summary>
    public class LowBatteryTracker
    {
        readonly Dictionary<string, int> warned = new Dictionary<string, int>();

        public bool Update(string part, Cell c)
        {
            if (!c.Battery.HasValue) return false;
            int level = c.Battery.Value <= 10 ? 10 : c.Battery.Value <= 20 ? 20 : 100;
            if (c.Charging || level == 100) { warned.Remove(part); return false; }
            int prev;
            if (warned.TryGetValue(part, out prev) && prev <= level) return false;
            warned[part] = level;
            return true;
        }
    }
}
