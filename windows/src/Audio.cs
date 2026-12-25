using System;
using System.Collections.Generic;
using System.Globalization;
using System.Runtime.InteropServices;
using System.Text.RegularExpressions;

namespace TandemBuds
{
    public class AudioState
    {
        public bool Paired, Connected, IsDefaultOutput;
        public string Name = "AirPods";
        public int Model;
        public float Volume;
    }

    /// <summary>Windows audio control for the paired AirPods. Use from one background thread only.</summary>
    public class Audio
    {
        class Endpoint
        {
            public string Id, DeviceId;
            public Guid Container;
            public bool Active;
            public IMMDevice Device;
        }

        const int Render = 0, Capture = 1, All = 2, Active = 1, StateMaskAll = 15;
        readonly IMMDeviceEnumerator devices = (IMMDeviceEnumerator)new MMDeviceEnumerator();
        readonly Dictionary<string, string> deviceIds = new Dictionary<string, string>();
        Guid container;
        string outputId;
        string lastOtherMic;

        public AudioState Read()
        {
            var state = new AudioState();
            Endpoint pods = null;
            foreach (var e in List(Render, StateMaskAll))
            {
                // Stereo (A2DP) endpoint of a device whose Bluetooth vendor is Apple.
                Match m = Regex.Match(e.DeviceId, @"0000110b-.*vid&0001004c_pid&([0-9a-f]{4})", RegexOptions.IgnoreCase);
                if (!m.Success) continue;
                int model = int.Parse(m.Groups[1].Value, NumberStyles.HexNumber);
                if (pods != null && !(e.Active && !pods.Active)) continue;
                pods = e;
                state.Model = model;
            }
            if (pods == null) { outputId = null; container = Guid.Empty; return state; }

            container = pods.Container;
            outputId = pods.Id;
            state.Paired = true;
            state.Connected = pods.Active;
            state.Name = ReadString(pods.Device, InterfaceName) ?? state.Name;
            state.IsDefaultOutput = DefaultId(Render, 1) == pods.Id;
            if (pods.Active) VolumeControl(pods.Device).GetMasterVolumeLevelScalar(out state.Volume);
            return state;
        }

        public void SetVolume(float v)
        {
            if (outputId == null) return;
            Guid none = Guid.Empty;
            VolumeControl(Get(outputId)).SetMasterVolumeLevelScalar(Math.Max(0, Math.Min(1, v)), ref none);
        }

        public void MakeDefaultOutput()
        {
            if (outputId != null) SetDefault(outputId);
        }

        /// <summary>Asks the Bluetooth audio driver to connect or disconnect. Windows finishes the job a few seconds later.</summary>
        public void SetConnected(bool connect)
        {
            int ok = 0, last = 0;
            foreach (var e in List(All, StateMaskAll))
            {
                if (container == Guid.Empty || e.Container != container || e.DeviceId.Length == 0) continue;
                object o;
                Guid iid = typeof(IKsControl).GUID;
                last = Get(e.DeviceId).Activate(ref iid, 1, IntPtr.Zero, out o);
                if (last != 0) continue;
                var p = new KsProperty { Set = new Guid("7FA06C40-B8F6-4C7E-8556-E8C33A12E54D"), Id = connect ? 0 : 1, Flags = 1 };
                int n;
                last = ((IKsControl)o).KsProperty(ref p, Marshal.SizeOf(p), IntPtr.Zero, 0, out n);
                if (last == 0) ok++;
            }
            if (ok == 0) throw new InvalidOperationException("Bluetooth driver refused (0x" + last.ToString("X8") + ").");
        }

        /// <summary>Keeps the default microphone off the AirPods, because using it drops playback to call quality.</summary>
        public void KeepMicOffAirPods()
        {
            if (container == Guid.Empty) return;
            var mics = List(Capture, Active);
            for (int role = 0; role < 3; role += 2)
            {
                string id = DefaultId(Capture, role);
                Endpoint current = mics.Find(x => x.Id == id);
                if (current == null) continue;
                if (current.Container != container) { lastOtherMic = id; continue; }

                Endpoint other = mics.Find(x => x.Id == lastOtherMic)
                    ?? mics.Find(x => x.Container != container && Regex.IsMatch(x.DeviceId, "hdaudio|intelaudio|usb", RegexOptions.IgnoreCase))
                    ?? mics.Find(x => x.Container != container);
                if (other != null) SetDefault(other.Id);
                return;
            }
        }

        static void SetDefault(string id)
        {
            var policy = (IPolicyConfig)new PolicyConfigClient();
            for (int role = 0; role < 3; role++) Marshal.ThrowExceptionForHR(policy.SetDefaultEndpoint(id, role));
        }

        IMMDevice Get(string id)
        {
            IMMDevice d;
            Marshal.ThrowExceptionForHR(devices.GetDevice(id, out d));
            return d;
        }

        string DefaultId(int flow, int role)
        {
            IMMDevice d;
            string id = null;
            if (devices.GetDefaultAudioEndpoint(flow, role, out d) == 0) d.GetId(out id);
            return id;
        }

        List<Endpoint> List(int flow, int mask)
        {
            var result = new List<Endpoint>();
            IMMDeviceCollection all;
            Marshal.ThrowExceptionForHR(devices.EnumAudioEndpoints(flow, mask, out all));
            int count;
            all.GetCount(out count);
            for (int i = 0; i < count; i++)
            {
                IMMDevice d;
                if (all.Item(i, out d) != 0) continue;
                var e = new Endpoint { Device = d };
                int state;
                d.GetId(out e.Id);
                d.GetState(out state);
                e.Active = state == Active;
                e.Container = ReadGuid(d, ContainerId);
                e.DeviceId = DeviceIdOf(d, e.Id);
                result.Add(e);
            }
            return result;
        }

        /// <summary>The driver-level device behind an endpoint, e.g. "{2}.\\?\bthenum#{0000110b-...". Empty if unknown.</summary>
        string DeviceIdOf(IMMDevice d, string endpointId)
        {
            string id;
            if (deviceIds.TryGetValue(endpointId, out id)) return id;
            object o;
            IConnector c;
            Guid iid = typeof(IDeviceTopology).GUID;
            if (d.Activate(ref iid, 1, IntPtr.Zero, out o) != 0 || ((IDeviceTopology)o).GetConnector(0, out c) != 0 ||
                c.GetDeviceIdConnectedTo(out id) != 0 || string.IsNullOrEmpty(id)) return "";
            return deviceIds[endpointId] = id;
        }

        static IAudioEndpointVolume VolumeControl(IMMDevice d)
        {
            object o;
            Guid iid = typeof(IAudioEndpointVolume).GUID;
            Marshal.ThrowExceptionForHR(d.Activate(ref iid, 1, IntPtr.Zero, out o));
            return (IAudioEndpointVolume)o;
        }

        static readonly PropertyKey InterfaceName = new PropertyKey { Set = new Guid("026E516E-B814-414B-83CD-856D6FEF4822"), Id = 2 };
        static readonly PropertyKey ContainerId = new PropertyKey { Set = new Guid("8C7ED206-3F8A-4827-B3AB-AE9E1FAEFC6C"), Id = 2 };

        static string ReadString(IMMDevice d, PropertyKey key)
        {
            string s = null;
            Read(d, key, v => { if (v.Type == 31) s = Marshal.PtrToStringUni(v.Pointer); });
            return s;
        }

        static Guid ReadGuid(IMMDevice d, PropertyKey key)
        {
            Guid g = Guid.Empty;
            Read(d, key, v => { if (v.Type == 72) g = (Guid)Marshal.PtrToStructure(v.Pointer, typeof(Guid)); });
            return g;
        }

        static void Read(IMMDevice d, PropertyKey key, Action<PropVariant> use)
        {
            IPropertyStore store;
            PropVariant v;
            if (d.OpenPropertyStore(0, out store) != 0 || store.GetValue(ref key, out v) != 0) return;
            try { use(v); } finally { PropVariantClear(ref v); }
        }

        [DllImport("ole32.dll")] static extern int PropVariantClear(ref PropVariant v);
    }

    [StructLayout(LayoutKind.Sequential)] struct PropertyKey { public Guid Set; public int Id; }
    [StructLayout(LayoutKind.Sequential)] struct PropVariant { public ushort Type, A, B, C; public IntPtr Pointer, Pointer2; }
    [StructLayout(LayoutKind.Sequential)] struct KsProperty { public Guid Set; public int Id, Flags; }

    [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")] class MMDeviceEnumerator { }
    [ComImport, Guid("870AF99C-171D-4F9E-AF0D-E63DF40C2BC9")] class PolicyConfigClient { }

    [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDeviceEnumerator
    {
        [PreserveSig] int EnumAudioEndpoints(int flow, int mask, out IMMDeviceCollection devices);
        [PreserveSig] int GetDefaultAudioEndpoint(int flow, int role, out IMMDevice device);
        [PreserveSig] int GetDevice([MarshalAs(UnmanagedType.LPWStr)] string id, out IMMDevice device);
    }

    [ComImport, Guid("0BD7A1BE-7A1A-44DB-8397-CC5392387B5E"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDeviceCollection
    {
        [PreserveSig] int GetCount(out int count);
        [PreserveSig] int Item(int index, out IMMDevice device);
    }

    [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDevice
    {
        [PreserveSig] int Activate(ref Guid iid, int context, IntPtr p, [MarshalAs(UnmanagedType.IUnknown)] out object o);
        [PreserveSig] int OpenPropertyStore(int access, out IPropertyStore store);
        [PreserveSig] int GetId([MarshalAs(UnmanagedType.LPWStr)] out string id);
        [PreserveSig] int GetState(out int state);
    }

    [ComImport, Guid("886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IPropertyStore
    {
        [PreserveSig] int GetCount(out int count);
        [PreserveSig] int GetAt(int index, out PropertyKey key);
        [PreserveSig] int GetValue(ref PropertyKey key, out PropVariant value);
    }

    [ComImport, Guid("2A07407E-6497-4A18-9787-32F79BD0D98F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IDeviceTopology
    {
        [PreserveSig] int GetConnectorCount(out int count);
        [PreserveSig] int GetConnector(int index, out IConnector connector);
    }

    [ComImport, Guid("9C2C4058-23F5-41DE-877A-DF3AF236A09E"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IConnector
    {
        [PreserveSig] int GetConnectorType(out int type);
        [PreserveSig] int GetDataFlow(out int flow);
        [PreserveSig] int ConnectTo(IConnector other);
        [PreserveSig] int Disconnect();
        [PreserveSig] int IsConnected(out int connected);
        [PreserveSig] int GetConnectedTo(out IConnector other);
        [PreserveSig] int GetConnectorIdConnectedTo([MarshalAs(UnmanagedType.LPWStr)] out string id);
        [PreserveSig] int GetDeviceIdConnectedTo([MarshalAs(UnmanagedType.LPWStr)] out string id);
    }

    [ComImport, Guid("28F54685-06FD-11D2-B27A-00A0C9223196"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IKsControl
    {
        [PreserveSig] int KsProperty(ref KsProperty property, int length, IntPtr data, int dataLength, out int returned);
    }

    [ComImport, Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioEndpointVolume
    {
        [PreserveSig] int RegisterControlChangeNotify(IntPtr p);
        [PreserveSig] int UnregisterControlChangeNotify(IntPtr p);
        [PreserveSig] int GetChannelCount(out int count);
        [PreserveSig] int SetMasterVolumeLevel(float db, ref Guid context);
        [PreserveSig] int SetMasterVolumeLevelScalar(float level, ref Guid context);
        [PreserveSig] int GetMasterVolumeLevel(out float db);
        [PreserveSig] int GetMasterVolumeLevelScalar(out float level);
    }

    // Undocumented but long-stable interface; Windows has no public API for changing the default device.
    [ComImport, Guid("F8679F50-850A-41CF-9C72-430F290290C8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IPolicyConfig
    {
        void Unused0(); void Unused1(); void Unused2(); void Unused3(); void Unused4();
        void Unused5(); void Unused6(); void Unused7(); void Unused8(); void Unused9();
        [PreserveSig] int SetDefaultEndpoint([MarshalAs(UnmanagedType.LPWStr)] string id, int role);
    }
}
