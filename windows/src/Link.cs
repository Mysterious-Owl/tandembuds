using System;
using System.Text;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Rfcomm;
using Windows.Devices.Enumeration;
using Windows.Networking.Sockets;
using Windows.Storage.Streams;

namespace TandemBuds
{
    /// <summary>Talks to TandemBuds on a paired phone directly over Bluetooth, so no Wi-Fi or internet is needed.
    /// One line each way: "release" (let the AirPods go) or "take" (connect them), answered by "ok".</summary>
    public class Link
    {
        static readonly RfcommServiceId Id = RfcommServiceId.FromUuid(new Guid("b7d3c1f4-5a52-4c0e-9d1b-7a6f2e4c8d10"));
        const SocketProtectionLevel Protection = SocketProtectionLevel.BluetoothEncryptionWithAuthentication;

        readonly Func<string, bool> handle;
        RfcommServiceProvider provider;
        StreamSocketListener listener;

        /// <param name="handle">Runs a command from the phone on a background thread; returns whether it worked.</param>
        public Link(Func<string, bool> handle) { this.handle = handle; }

        /// <summary>Starts listening. Call again after Bluetooth was turned off and on.</summary>
        public void Start()
        {
            Stop();
            provider = WinRt.Wait(RfcommServiceProvider.CreateAsync(Id));
            listener = new StreamSocketListener();
            listener.ConnectionReceived += (s, e) => Serve(e.Socket);
            WinRt.Wait(listener.BindServiceNameAsync(Id.AsString(), Protection));
            provider.StartAdvertising(listener);
        }

        public void Stop()
        {
            if (provider != null) try { provider.StopAdvertising(); } catch (Exception) { }
            if (listener != null) listener.Dispose();
            provider = null;
            listener = null;
        }

        void Serve(StreamSocket socket)
        {
            try
            {
                using (socket)
                {
                    bool ok = handle(ReadLine(socket));
                    WriteLine(socket, ok ? "ok" : "no");
                    // Closing at once can drop the reply; the phone closes first.
                    ReadLine(socket);
                }
            }
            catch (Exception) { /* The phone went away; it reports that itself. */ }
        }

        /// <summary>Asks paired phones in turn. Blocks for some seconds if one is out of range.</summary>
        public static bool Ask(string command)
        {
            foreach (var info in WinRt.Wait(DeviceInformation.FindAllAsync(BluetoothDevice.GetDeviceSelectorFromPairingState(true)), 5))
            {
                try
                {
                    using (var device = WinRt.Wait(BluetoothDevice.FromIdAsync(info.Id)))
                    {
                        if (device == null || device.ClassOfDevice.MajorClass != BluetoothMajorClass.Phone) continue;
                        foreach (var service in WinRt.Wait(device.GetRfcommServicesForIdAsync(Id, BluetoothCacheMode.Uncached), 10).Services)
                            using (var socket = new StreamSocket())
                            {
                                WinRt.Wait(socket.ConnectAsync(service.ConnectionHostName, service.ConnectionServiceName, Protection), 10);
                                WriteLine(socket, command);
                                if (ReadLine(socket) == "ok") return true;
                            }
                    }
                }
                catch (Exception) { /* Out of range or Bluetooth off: try the next one. */ }
            }
            return false;
        }

        static void WriteLine(StreamSocket socket, string line)
        {
            var w = new DataWriter(socket.OutputStream);
            w.WriteBytes(Encoding.ASCII.GetBytes(line + "\n"));
            WinRt.Wait(w.StoreAsync());
            w.DetachStream();
        }

        static string ReadLine(StreamSocket socket)
        {
            var r = new DataReader(socket.InputStream);
            var line = new StringBuilder();
            while (line.Length < 32 && WinRt.Wait(r.LoadAsync(1), 6) == 1)
            {
                char c = (char)r.ReadByte();
                if (c == '\n') break;
                line.Append(c);
            }
            r.DetachStream();
            return line.ToString();
        }
    }
}
