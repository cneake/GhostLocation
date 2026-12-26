import java.io.RandomAccessFile;
import java.io.File;
public class LockTest {
    public static void main(String[] args) throws Exception {
        String dir = "C:/Users/Administrator/.gradle/native/c067742578af261105cb4f569cf0c3c89f3d7b1fecec35dd04571415982c5e48/windows-amd64";
        // 1. open the existing gradle-created lock
        try {
            RandomAccessFile f = new RandomAccessFile(dir + "/native-platform.dll.lock", "rw");
            System.out.println("OPEN existing dll.lock: OK");
            f.close();
        } catch (Exception e) {
            System.out.println("OPEN existing dll.lock FAIL: " + e.getMessage());
        }
        // 2. create new lock in same dir
        try {
            RandomAccessFile f = new RandomAccessFile(dir + "/probe_same_dir.lock", "rw");
            System.out.println("CREATE new lock in same dir: OK");
            f.close();
            new File(dir + "/probe_same_dir.lock").delete();
        } catch (Exception e) {
            System.out.println("CREATE new lock in same dir FAIL: " + e.getMessage());
        }
    }
}
