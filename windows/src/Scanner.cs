using System;
using Windows.Devices.Bluetooth.Advertisement;
using Windows.Storage.Streams;

namespace TandemBuds
{
    /// <summary>Listens for AirPods broadcasts and ignores ones that look like someone else's.</summary>
    public class Scanner
    {
        const int MinSignal = -78;
        static readonly TimeSpan AddressTimeout = TimeSpan.FromSeconds(10);

        readonly object gate = new object();
        BluetoothLEAdvertisementWatcher watcher;
        ulong address;
        DateTime lastSeen;

        /// <summary>Model of the paired AirPods. Nothing is reported until this is known.</summary>
        public volatile int Model;
        /// <summary>Raised on a background thread.</summary>
        public event Action<PodStatus> Received;

        /// <summary>Starts, or restarts after Bluetooth was turned off and on.</summary>
        public void EnsureRunning()
        {
            if (watcher != null && (watcher.Status == BluetoothLEAdvertisementWatcherStatus.Started ||
                                    watcher.Status == BluetoothLEAdvertisementWatcherStatus.Created)) return;
            if (watcher != null) watcher.Received -= OnReceived;
            watcher = new BluetoothLEAdvertisementWatcher();
            watcher.ScanningMode = BluetoothLEScanningMode.Passive;
            watcher.Received += OnReceived;
            watcher.Start();
        }

        public void Stop()
        {
            if (watcher != null) try { watcher.Stop(); } catch (Exception) { }
        }

        void OnReceived(BluetoothLEAdvertisementWatcher w, BluetoothLEAdvertisementReceivedEventArgs e)
        {
            if (Model == 0 || e.RawSignalStrengthInDBm < MinSignal) return;
            foreach (var m in e.Advertisement.ManufacturerData)
            {
                if (m.CompanyId != 0x004C) continue;
                var data = new byte[m.Data.Length];
                DataReader.FromBuffer(m.Data).ReadBytes(data);
                PodStatus s = PodStatus.Parse(data);
                if (s == null || s.Model != Model) continue;
                lock (gate)
                {
                    // Addresses rotate, so follow one until it goes quiet, then accept a new one.
                    DateTime now = DateTime.UtcNow;
                    if (e.BluetoothAddress != address && now - lastSeen < AddressTimeout) continue;
                    address = e.BluetoothAddress;
                    lastSeen = now;
                }
                var h = Received;
                if (h != null) h(s);
            }
        }
    }
}
