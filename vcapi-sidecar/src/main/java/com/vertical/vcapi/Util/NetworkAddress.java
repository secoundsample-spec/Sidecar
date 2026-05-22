// Source - https://stackoverflow.com/a/32170974
// Posted by Jesus Flores, modified by community. See post 'Timeline' for change history
// Retrieved 2026-03-30, License - CC BY-SA 3.0
//
// Vertical modifications:
// 10-Apr-2026 GLM      Allow VM MACs to go through for us.
//
package com.vertical.vcapi.Util;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.Enumeration;

public class NetworkAddress {

    public static String GetAddress(String addressType) {
        String address = "";
        InetAddress lanIp = null;
        try {

            String ipAddress = null;
            Enumeration<NetworkInterface> net = null;
            net = NetworkInterface.getNetworkInterfaces();

            while (net.hasMoreElements()) {
                NetworkInterface element = net.nextElement();
                Enumeration<InetAddress> addresses = element.getInetAddresses();
                
                while (addresses.hasMoreElements() &&
                       element.getHardwareAddress() !=null &&
                       element.getHardwareAddress() .length > 0
                       //&& !isVMMac(element.getHardwareAddress())
		       ) {
                    InetAddress ip = addresses.nextElement();
                    if (ip instanceof Inet4Address) {

                        if (ip.isSiteLocalAddress()) {
                            ipAddress = ip.getHostAddress();
                            lanIp = InetAddress.getByName(ipAddress);
                        }

                    }

                }
            }

            if (lanIp == null)
                return null;

            if (addressType.equals("ip")) {

                address = lanIp.toString().replaceAll("^/+", "");

            } else if (addressType.equals("mac")) {

                address = getMacAddress(lanIp);

            } else {

                throw new Exception("Specify \"ip\" or \"mac\"");

            }

        } catch (UnknownHostException ex) {

            ex.printStackTrace();

        } catch (SocketException ex) {

            ex.printStackTrace();

        } catch (Exception ex) {

            ex.printStackTrace();

        }

        return address;

    }

    private static String getMacAddress(InetAddress ip) {
        String address = null;
        try {

            NetworkInterface network = NetworkInterface.getByInetAddress(ip);
            byte[] mac = network.getHardwareAddress();

            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < mac.length; i++) {
                sb.append(String.format("%02X%s", mac[i], (i < mac.length - 1) ? "-" : ""));
            }
            address = sb.toString();

        } catch (SocketException ex) {

            ex.printStackTrace();

        }

        return address;
    }

    private static boolean isVMMac(byte[] mac) {
        if(null == mac) return false;
        byte invalidMacs[][] = {
                {0x00, 0x05, 0x69},             //VMWare
                {0x00, 0x1C, 0x14},             //VMWare
                {0x00, 0x0C, 0x29},             //VMWare
                {0x00, 0x50, 0x56},             //VMWare
                {0x08, 0x00, 0x27},             //Virtualbox
                {0x0A, 0x00, 0x27},             //Virtualbox
                {0x00, 0x03, (byte)0xFF},       //Virtual-PC
                {0x00, 0x15, 0x5D}              //Hyper-V
        };

        for (byte[] invalid: invalidMacs){
            if (invalid[0] == mac[0] && invalid[1] == mac[1] && invalid[2] == mac[2]) return true;
        }

        return false;
    }

    /**
     * Finds the local IPv4 address used to route to a destination.
     * @param destination FQDN or IPv4 address (e.g., "google.com" or "1.1.1.1")
     * @return The local IPv4 address as a String
     */
    public static String getLocalRoutingAddress(String destination) throws Exception {
        // Step 1: Resolve destination to an InetAddress (handles DNS lookup)
        InetAddress destAddr = InetAddress.getByName(destination);

        // Step 2: Use a DatagramSocket to "probe" the routing table
        // Port 65530 is arbitrary; no packets are actually sent
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(destAddr, 65530);
            
            // Get the local address assigned to this "connection"
            InetAddress localAddr = socket.getLocalAddress();
            
            return localAddr.getHostAddress();
        }
    }
}
