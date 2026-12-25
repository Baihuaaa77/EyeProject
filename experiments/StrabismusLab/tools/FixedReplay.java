import com.zkyjss.eyeproject.strabismuslab.LabFixedReplay;
import java.nio.file.Files;
import java.nio.file.Path;

/** 单一 JVM 批量复算。输入目录只读，结果使用清单中给定的独立路径。 */
public final class FixedReplay {
    public static void main(String[] args) throws Exception {
        int failed = 0;
        for (String row : Files.readAllLines(Path.of(args[0]))) {
            if (row.isBlank()) continue;
            String[] cols = row.split("\t");
            Path data = Path.of(cols[0]);
            Path output = Path.of(cols[1]);
            try {
                if (output.toAbsolutePath().normalize().startsWith(data.toAbsolutePath().normalize())) {
                    throw new IllegalArgumentException("输出路径与样本重叠");
                }
                String summary = Files.readString(data.resolve("session_summary.json"));
                String patches = Files.readString(data.resolve("eye_patches.jsonl"));
                String result = LabFixedReplay.INSTANCE.analyzeJson(summary, patches);
                Files.createDirectories(output.getParent());
                Files.writeString(output, result);
                System.out.println(output.getFileName());
            } catch (Exception e) {
                System.err.println(output.getFileName() + " " + e);
                failed++;
            }
        }
        if (failed > 0) throw new IllegalStateException("复算失败 " + failed);
    }
}
