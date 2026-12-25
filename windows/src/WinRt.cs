using System;
using System.Threading;
using Windows.Foundation;

namespace TandemBuds
{
    /// <summary>The compiler that ships with Windows cannot "await" Windows Runtime calls, so background threads wait for them.</summary>
    static class WinRt
    {
        public static T Wait<T>(IAsyncOperation<T> op, int seconds = 3) { Finish(op, seconds); return op.GetResults(); }
        public static void Wait(IAsyncAction op, int seconds = 3) { Finish(op, seconds); op.GetResults(); }

        static void Finish(IAsyncInfo op, int seconds)
        {
            for (int i = 0; op.Status == AsyncStatus.Started; i++)
            {
                if (i > seconds * 100) { op.Cancel(); throw new TimeoutException("Windows did not respond in time."); }
                Thread.Sleep(10);
            }
        }
    }
}
