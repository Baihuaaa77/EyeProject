import Foundation
import EyeScreening
import onnxruntime_objc

/// 仅在眼位分析线程首次推理时创建会话。运行时和模型都留在本机。
final class AppleEyeTensors: NSObject, EyeTensorRuntime {
    static let shared = AppleEyeTensors()
    private static let sessions: Sessions? = {
        do { return try Sessions() }
        catch {
            NSLog("双灯眼部模型加载失败 %@", error.localizedDescription)
            return nil
        }
    }()

    private final class Sessions {
        let environment: ORTEnv
        let iris: ORTSession
        let glint: ORTSession

        init() throws {
            guard let irisPath = Bundle.main.path(forResource: "iris", ofType: "onnx"),
                  let glintPath = Bundle.main.path(forResource: "glint", ofType: "onnx") else {
                throw CocoaError(.fileNoSuchFile)
            }
            let env = try ORTEnv(loggingLevel: .warning)
            let options = try ORTSessionOptions()
            try options.setIntraOpNumThreads(1)
            environment = env
            iris = try ORTSession(env: env, modelPath: irisPath, sessionOptions: options)
            glint = try ORTSession(env: env, modelPath: glintPath, sessionOptions: options)
        }
    }

    func predict(iris: Bool, input: KotlinFloatArray) -> KotlinFloatArray? {
        autoreleasepool {
            guard let models = Self.sessions, let pixels = NSMutableData(length: Int(input.size) * 4) else { return nil }
            EyeTensorBridge.shared.write(input: input, destination: pixels.mutableBytes.assumingMemoryBound(to: Float.self))
            let shape: [NSNumber] = [1, NSNumber(value: iris ? 1 : 2), 96, 160]
            let session = iris ? models.iris : models.glint
            let outputCount = iris ? 3 * 96 * 160 : 3
            do {
                let tensor = try ORTValue(tensorData: pixels, elementType: .float, shape: shape)
                let results = try session.run(withInputs: ["pixels": tensor], outputNames: ["result"], runOptions: nil)
                guard let result = results["result"] else { return nil }
                let data = try result.tensorData()
                guard data.length == outputCount * 4 else { return nil }
                return BgraPixels.shared.floats(base: data.mutableBytes.assumingMemoryBound(to: Float.self),
                                                count: Int32(outputCount))
            } catch {
                return nil
            }
        }
    }
}
