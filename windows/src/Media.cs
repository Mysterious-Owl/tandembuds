using System;
using System.Collections.Generic;
using Windows.Media.Control;

namespace TandemBuds
{
    /// <summary>Pauses and resumes whatever is playing (Spotify, browsers, and so on). Call off the UI thread.</summary>
    public class Media
    {
        readonly HashSet<string> pausedApps = new HashSet<string>();

        /// <returns>How many apps were paused.</returns>
        public int Pause()
        {
            foreach (var s in Sessions())
            {
                if (s.GetPlaybackInfo().PlaybackStatus != GlobalSystemMediaTransportControlsSessionPlaybackStatus.Playing) continue;
                if (WinRt.Wait(s.TryPauseAsync())) pausedApps.Add(s.SourceAppUserModelId);
            }
            return pausedApps.Count;
        }

        /// <summary>Resumes only what Pause stopped, and only if it is still paused.</summary>
        public void Resume()
        {
            foreach (var s in Sessions())
                if (pausedApps.Contains(s.SourceAppUserModelId) &&
                    s.GetPlaybackInfo().PlaybackStatus == GlobalSystemMediaTransportControlsSessionPlaybackStatus.Paused)
                    WinRt.Wait(s.TryPlayAsync());
            pausedApps.Clear();
        }

        static IEnumerable<GlobalSystemMediaTransportControlsSession> Sessions()
        {
            return WinRt.Wait(GlobalSystemMediaTransportControlsSessionManager.RequestAsync()).GetSessions();
        }
    }
}
