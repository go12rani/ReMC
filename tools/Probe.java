/** Smoke test run by the native launcher: prints runtime facts, touches modules/zip/net/crypto. Compile: tools/build-probe.sh */
public class Probe {
    public static void main(String[] a) throws Exception {
        System.out.println("PROBE java.version=" + System.getProperty("java.version"));
        System.out.println("PROBE java.vm.name=" + System.getProperty("java.vm.name"));
        System.out.println("PROBE os.arch=" + System.getProperty("os.arch") + " os.name=" + System.getProperty("os.name"));
        System.out.println("PROBE java.home=" + System.getProperty("java.home"));
        System.out.println("PROBE cpus=" + Runtime.getRuntime().availableProcessors() + " maxMemMB=" + Runtime.getRuntime().maxMemory() / 1048576);
        System.out.println("PROBE tz=" + java.util.TimeZone.getDefault().getID());
        System.out.println("PROBE sha256=" + java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest("remc".getBytes())));
        try (var z = new java.util.zip.ZipOutputStream(new java.io.ByteArrayOutputStream())) { z.putNextEntry(new java.util.zip.ZipEntry("x")); }
        System.out.println("PROBE zip=ok");
        System.out.println("PROBE dns=" + java.net.InetAddress.getByName("localhost"));
        if (a.length > 0 && a[0].equals("tls")) {
            var c = (javax.net.ssl.HttpsURLConnection) new java.net.URL("https://fill.papermc.io/").openConnection();
            c.setConnectTimeout(8000); System.out.println("PROBE tls=" + c.getResponseCode());
        }
        System.out.println("PROBE done");
    }
}
