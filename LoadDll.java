public class LoadDll {
    public static void main(String[] a) {
        String p = "C:/Users/Administrator/.gradle/native/c067742578af261105cb4f569cf0c3c89f3d7b1fecec35dd04571415982c5e48/windows-amd64/native-platform.dll";
        try { System.load(p); System.out.println("DLL LOAD OK"); }
        catch (Throwable e) { System.out.println("DLL LOAD FAIL: " + e); }
        String l = p + ".lock";
        try { java.io.RandomAccessFile f = new java.io.RandomAccessFile(l, "rw"); System.out.println("LOCK OPEN OK"); f.close(); }
        catch (Exception e) { System.out.println("LOCK FAIL: " + e); }
    }
}
