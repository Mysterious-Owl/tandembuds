using System;
using System.Collections.Generic;
using System.Threading;
using Windows.Foundation;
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
                if (Wait(s.TryPauseAsync())) pausedApps.Add(s.SourceAppUserModelId);
            }
            return pausedApps.Count;
        }

        /// <summary>Resumes only what Pause stopped, and only if it is still paused.</summary>
        public void Resume()
        {
            foreach (var s in Sessions())
                if (pausedApps.Contains(s.SourceAppUserModelId) &&
                    s.GetPlaybackInfo().PlaybackStatus == GlobalSystemMediaTransportControlsSessionPlaybackStatus.Paused)
                    Wait(s.TryPlayAsync());
            pausedApps.Clear();
        }

        static IEnumerable<GlobalSystemMediaTransportControlsSession> Sessions()
        {
            return Wait(GlobalSystemMediaTransportControlsSessionManager.RequestAsync()).GetSessions();
        }

        // The compiler that ships with Windows cannot "await" these, so wait on the worker thread.
        static T Wait<T>(IAsyncOperation<T> op)
        {
            for (int i = 0; op.Status == AsyncStatus.Started; i++)
            {
                if (i > 300) throw new TimeoutException("Media control did not respond.");
                Thread.Sleep(10);
            }
            return op.GetResults();
        }
    }
}
