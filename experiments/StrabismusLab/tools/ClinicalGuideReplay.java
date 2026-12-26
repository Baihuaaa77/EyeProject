import com.zkyjss.eyeproject.core.camera.GrayImage;
import com.zkyjss.eyeproject.core.camera.LandmarkGeometry;
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame;
import com.zkyjss.eyeproject.strabismuslab.*;
import com.zkyjss.eyeproject.core.model.EyeLandmarks;
import com.zkyjss.eyeproject.core.model.FaceMetrics;
import java.io.*;
import java.util.List;

/** 输入仅含 RGB 导出的灰度裁片、虹膜/人脸关键点、焦距和时序，完全独立于参考距离。 */
class ClinicalGuideReplay {
    record Crop(int x, int y, int width, int height, byte[] gray) {
        static Crop read(DataInputStream in) throws IOException {
            int x = in.readInt(), y = in.readInt(), w = in.readInt(), h = in.readInt();
            byte[] bytes = new byte[Math.multiplyExact(w, h)];
            in.readFully(bytes);
            return new Crop(x, y, w, h, bytes);
        }

        int[] copy(int left, int top, int w, int h) {
            int lx = left - x, ly = top - y;
            if (lx < 0 || ly < 0 || lx + w > width || ly + h > height) return null;
            int[] roi = new int[w * h];
            for (int row = 0; row < h; row++) {
                int start = (ly + row) * width + lx;
                for (int col = 0; col < w; col++) roi[row * w + col] = gray[start + col] & 255;
            }
            return roi;
        }
    }

    record Frame(int width, int height, Crop right, Crop left) implements GrayImage {
        public int getWidth() { return width; }
        public int getHeight() { return height; }
        public int[] grayRegion(int x, int y, int w, int h) {
            int[] a = right.copy(x, y, w, h);
            if (a == null) a = left.copy(x, y, w, h);
            if (a == null) throw new IllegalArgumentException("生产算法读取范围超出 RGB 裁片");
            return a;
        }
    }

    private static float[] readFloats(DataInputStream in, int expected) throws IOException {
        int count = in.readInt();
        if (count != 0 && count != expected) throw new IOException("关键点或姿态数据长度错误");
        float[] a = new float[count];
        for (int i = 0; i < count; i++) a[i] = in.readFloat();
        return a;
    }

    // 使用相同的头姿、眨眼与距离窗口，只移除虹膜灰度边界信息作为对照。
    private static EyeLandmarks unrefined(EyeLandmarks eye) {
        return eye == null ? null : new EyeLandmarks(eye.getLabel(), eye.getEarPoints(), eye.getIrisPoints(),
                eye.getIrisDiameterPx(), 0f, null, 0f);
    }

    private static ClinicalRun newGuide(long t) {
        return new ClinicalRun("S1-AAAA-0001", false, 1, "iOS", "REPLAY", "1.7.0", "replay", 7.3, t);
    }

    static String read(ClinicalRun run, StrabismusLabEngine lab, FaceMetrics face, int w, int h, float focal, long t) {
        var frame = new FaceLandmarkFrame(face == null ? List.of() : List.of(face), w, h, 0, 0, 30f, null, t, t);
        var intrinsics = new LabCameraIntrinsics(focal, focal, w * .5, h * .5, 7.3, 47.0);
        ClinicalGuide guide;
        if (lab != null) {
            lab.onFrameWithAudit(frame, intrinsics, t, new LabFrameCaptureMeta());
            guide = ClinicalS1.INSTANCE.guidance(lab.getLive().getValue());
        } else {
            run.frame(frame, intrinsics, t, new LabFrameCaptureMeta());
            guide = run.getGuide();
            if (run.getPressedMs() >= 0 || run.getFrameCount() != 0) throw new AssertionError("引导误开录");
        }
        return (guide.getPosition() < 0 ? "" : guide.getReading().split(" ")[0]) + "," + (guide.getReady() ? 1 : 0);
    }

    public static void main(String[] args) throws IOException {
        var in = new DataInputStream(new BufferedInputStream(System.in));
        System.out.println("index,ptsUs,sourceUs,labCm,labReady,baseCm,baseReady,guideCm,guideReady");
        int n = in.readInt();
        ClinicalRun base = null, target = null;
        var lab = new StrabismusLabEngine("iOS", "REPLAY");
        for (int i = 0; i < n; i++) {
            if (i != in.readInt()) throw new IOException("RGB 帧序号错误");
            long pts = in.readLong(), source = in.readLong(), time = source / 1000;
            int w = in.readInt(), h = in.readInt();
            float focal = in.readFloat();
            readFloats(in, 30);
            float[] full = readFloats(in, 478 * 3), matrix = readFloats(in, 16);
            var frame = new Frame(w, h, Crop.read(in), Crop.read(in));
            if (i == 0) {
                base = newGuide(time);
                target = newGuide(time);
                lab.startFixedNearSession(target.getConfig(), time, false, 0);
            }
            FaceMetrics face = full.length == 0 ? null : LandmarkGeometry.INSTANCE.face(full, matrix, frame, false);
            FaceMetrics raw = face == null ? null : new FaceMetrics(face.getFaceBox(), unrefined(face.getLeftEye()),
                unrefined(face.getRightEye()), null, null, face.getHeadPose());
            System.out.println(i + "," + pts + "," + source + "," + read(null, lab, face, w, h, focal, time)
                + "," + read(base, null, raw, w, h, focal, time)
                + "," + read(target, null, face, w, h, focal, time));
        }
        if (in.read() != -1) throw new IOException("RGB 末尾有额外数据");
    }
}
