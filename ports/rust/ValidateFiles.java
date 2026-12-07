// For validate-parity.py (single-file program, run with engine-core's classes on the class path):
// decodes each snapshot file given and prints `ok`, `corrupt <check>` or `other`, as
// examples/validate_files.rs does.
import io.mateu.zcbe.core.SnapshotCodec;
import java.nio.file.Files;
import java.nio.file.Path;

public class ValidateFiles {
    public static void main(String[] args) throws Exception {
        StringBuilder out = new StringBuilder();
        for (String a : args) {
            byte[] bytes = Files.readAllBytes(Path.of(a));
            String line;
            try {
                SnapshotCodec.decode(bytes);
                line = "ok";
            } catch (IllegalArgumentException e) {
                String m = String.valueOf(e.getMessage());
                line = m.startsWith("corrupt snapshot of hotel") ? "corrupt " + m.substring(m.indexOf(": ") + 2) : "other";
            } catch (Throwable t) {
                line = "other";
            }
            out.append(line).append('\n');
        }
        System.out.print(out);
    }
}
