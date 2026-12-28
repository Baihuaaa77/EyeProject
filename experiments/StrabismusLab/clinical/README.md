# 眼位采集 1.7.2（32）

这是 StrabismusLab 的独立研究采集端。安卓和 iPhone 都显示「眼位采集」，可与原科研版并存。仅用前摄，不采集声音，不在手机上展示测量结果。医生操作见 [单页说明](医生操作单.md)。

## 冻结范围

| 项目 | S1-33-CENTER-8-V1 |
| --- | --- |
| 条件 | 看近 33 cm，距离引导允许 30 至 36 cm，竖屏。两次使用同一部手机并保持佩镜状态 |
| 步骤 | 研究编号、佩镜选择、准备、人工点「现在开始」、倒计时 5 秒、常亮反应缓冲 0.5 秒、光码 8 秒 |
| 灯位 | 与 1.6 中心单灯对照同形同位。白色圆盘名义直径 32 mm，中心蓝色固视靶 2.8 mm。暗相保留蓝点 |
| 时序 | 复用共享 LabFixedPlan 单灯序列，64 个时隙，每个 125 ms，32 亮。6 秒结果只供离线观察 |
| 循环 | 每人两条。录满且原片与日志配齐即计一条。算法拒判同样归档。中断留痕并保留原条次，可继续或结束本例 |
| 辅助 | 双端内置相同的 9 段合成普通话短句与 4 个提示音。准备、倒计时和完成时反馈，编码期间避免振动影响成像 |
| 屏幕 | 从距离引导至录制结束请求系统最大亮度、保持唤醒，退出或失去活动状态时恢复。保存设置采样值，实际发光强度还受设备状态影响 |

引导使用已有的 RGB 虹膜测距算法。直接在同帧眼区多行搜索虹膜边界，取精修直径，遇到眼睑或反光影响时沿用共享质量规则。结合像素焦距、11.7 mm 的标称虹膜直径与离轴修正估计距离。引导期取最近三帧的中位数。点击后使用 Lab 的原测距与眨眼保护；中途距离、验码与虹膜质量只记入研究记录。开录前若虹膜落在画面外，提示居中。TrueDepth 只用作既往回放的参考，本版不要求深度相机。

iOS 复用 Lab 的相机内参与单灯组件，按机型沿用前摄横向偏移。安卓用 CameraX 绑定的前摄、Camera2 报告的焦距、有效传感器范围和输出宽高比。没有可靠的个体虹膜直径或设备校准时，读数是估计值。显示尺寸沿用 1.6 的逻辑毫米。安卓光源中心按居中前摄近似，优先试中心挖孔机型。实际屏幕、挖孔、显示缩放和相机时延必须在目标机型核对。

## SPCT 登记

选佩镜状态后即可登记。内、外、右高、左高按患者偏斜方向填写正数 Δ，支持小数点前至多三位、小数点后至多两位。0Δ 是实测为零，未测留空值。清空后可以直接跳过。只录入与本次 33 cm 及佩镜条件一致的读数。登记不参与算法计算，手机不回显预测。

每次按「现在开始」时随 dataset_meta.json 内的 spct 字段归档，沿用整条签收校验。中断重试和重启后第二条从同一编号、同一佩镜的存档恢复。离线 spct.csv 和 pairs.csv 每编号一行。spctStatus 为 RECORDED、SKIPPED、NOT_RECORDED（旧版无字段）、INVALID 或 CONFLICT（需核查）。每轴保留方向和非负大小，不自动给方向加符号。使用本版复算工具读取，不从手机预测推算临床值。

## 测试记录和分享

首页使用四位短号。测试记录页保留设备代号、按编号分组的每次尝试、当地日期时间和 SPCT 原值。不同设备或重装后短号可能重复，请以完整 subjectId 关联数据。院内台账按设备代号和四位短号登记。光学预测不在界面展示。

点选若干编号后分享所选，未点选时按钮明确为分享全部。系统分享需人工确认，原始 ZIP 含面部视频，未加密，务必使用经批准的传输渠道。选择分享目标不等于传输成功。导出的包只包含采集档案，全部尝试一并保留。手机上的分享临时副本在下次打包时清理超过一天的旧包，原件不变。「另存全部」仍可保留本机副本。研究端照常通过 --source 导入。

## 首次真机验收

1. 选一例非患者试录。用尺子量屏幕到眼前的距离，先在约 33 cm 停住，等 3 秒确认不会自动开录。再分别向前后移出绿色范围，检查方向，回到 33 cm。建议先戴一副眼镜。
2. 手动开始两次，核对箭头、倒计时、声音、亮度恢复、蓝点不跳动和同一编号的 2/2。中间重新坐好。另用单独编号试切后台，确认中断记录保留、进度不误计。
3. 导入后检查双眼眼区是否存在、实际分辨率、帧间隔、相机时间对应、亮灯时隙、两条配对和拒判原因。设备的实测记录独立审核。勿将模拟器或试录计入正式病例。
4. 若 Android 同一机型系统性偏远或偏近，先核对真实距离、Camera2 镜头与裁切；若画面清晰而双眼普遍无有效码，核对实际曝光、屏幕时序和帧时钟。保持封存记录，避免靠反复重测挑出可用值。

## 本机导入和复算

1.7.1 会写入五秒倒计时。1.7.0 仍按三秒解析。旧 iOS 版本若录满且仅索引首帧、标记 MP4_INDEX，电脑会逐帧解码，与原始日志的相对时刻核对。全数相符后在输出目录 recovered 下单独写出索引。RECOVERED_INDEX 允许复算，保留原状态和条次，不计入正式完成配对。

记录含可识别的面部影像。事先完成项目要求的授权与登记，每个编号首条前登记一次同条件 SPCT 或明确跳过，院内单独保管身份对照。无需在手机填写姓名。安卓内部目录禁用备份，iOS 的 ClinicalS1 目录标记为不参加备份。人工导出的副本由接收方管理，请选择项目指定的本地目录。导入不会删除、修改手机或覆盖已有样本。

解压配套离线包，在研究电脑上把安卓 ZIP 或 iPhone 的 ClinicalS1 文件夹拖到「01-拖入导出包或目录.cmd」。也可使用 02 读取已配对并解锁的 iPhone，03 读取已启用调试且授权的安卓，04 直接复算入库记录。安卓临床机可只用系统文件传输，无需启用 USB 调试。离线包内置与此版本配套的 JVM 分析器，使用电脑现有 Python 3.10+、Java 17+ 和 ffprobe。直接 USB 读取还分别需要 pymobiledevice3 或 adb。

原始数据统一进入 E:\MyProjects\AierEye\StrabismusDataset\ClinicalS1。每次只新增无冲突记录，核对 SHA256SUMS。断电遗留的未封包资料单独进入 ClinicalS1-fragments。电脑输出写到工具同级 build/clinical17/offline 下的新时间戳目录。手动命令在含 tools 子目录的路径执行。

```powershell
python -B tools/clinical_s1.py --source "D:\研究交接\ClinicalS1-1798200000000.zip"
python -B tools/clinical_s1.py --iphone
python -B tools/clinical_s1.py --android
python -B tools/clinical_s1.py --replay
```

| 产物 | 用法 |
| --- | --- |
| import.json | 区分新增、重复和未封包的记录 |
| dataset_eval.json、audit.csv | 先跑原有基础核验，再核对灯位、码序、曝光、亮度、逐行眼区、视频解码时标和传感器时间 |
| recordings.csv | 每次尝试一行。archive 表示档案，usable 表示冻结算法与显示完整性联合通过。未通过则保留原因，数值留空 |
| pairs.csv | 按完整研究编号和原条次配对，首条拒判不补位。重复条次或佩镜冲突单列 |
| spct.csv | 每个编号的原始临床参照、登记状态与两条样本标识 |
| summary.json | 总数、按裸眼和戴镜分层的通过数及配对差异。试录和临床样本需按登记表区分 |
| review、audit-jars.txt | 逐次 KMP 重算详情、运行组件摘要。八秒为主，六秒为离线观察 |

输出的 hdeAsymmetryPrism 是双眼水平不对称量，hdeVergencePrism 含近距离聚合，vdePrism 是垂直原始量。三列为研究量，不能把未校准的水平或垂直量当作临床诊断。若导入命令返回 2，检查存档、缺封包、重复条次、相机时钟或设备复算差异。CAMERA_CLOCK_UNALIGNED 表示该条没有可配对的传感器时刻，technicalReason 另存原算法原因。仅有光学拒判或现场中断仍可正常完成核验。

## 归档和开发

手机每次点击单独新建样本目录，含未叠加的 H.264 原片 original.mp4、逐帧视频索引 video_frames.jsonl、眼区灰度块 eye_patches.jsonl、frames.jsonl 与 frames.csv、显示事件 display_events.jsonl、session_summary.json、dataset_meta.json、capture_status.json 和 SHA256SUMS。原片保存进入分析的画面，编码器有分辨率限制时会缩小；不保证相机传感器的每一帧都被处理。受试者单侧眼区不可得时保留空值。算法拒判仍然完整保存；系统中断、写盘或编码失败的残片另标。显示事件来自屏幕刷新回调，不能直接等同于屏幕光度测量。

安卓同帧视频索引增加 camera2 原始传感器时刻、配对基准、偏移、相机编号、像素焦距、物理焦距和裁切记录。相机明确使用 REALTIME 时绝不改基准。来源未知时只在原时刻无法配对、补入开机后的休眠时长可配对时才使用估计值。无法对应的帧保留，但不参与时序验码。设备侧结果留在研究档案中，界面只报告保存状态。

源码位于 experiments/StrabismusLab/clinical。双端使用 shared/screening 的 ClinicalS1 与 LabFixedReplay，沿用原 Lab 默认行为。源码构建在 EyeProject 工作树根目录执行。

```powershell
.\gradlew.bat :app:compileDebugKotlin
.\gradlew.bat -p shared :model:jvmTest :domain:jvmTest :screening:jvmTest :screening:jvmJar
.\gradlew.bat :strabismus-lab:assembleDebug :strabismus-lab:testDebugUnitTest :strabismus-clinical:testDebugUnitTest :strabismus-clinical:assembleRelease :strabismus-clinical:lintRelease
Set-Location experiments/StrabismusLab
python -B tools/test_clinical_s1.py
python -B tools/package_clinical_s1.py build/clinical17/Clinical-S1-offline
```

安卓发布包仅含 arm64-v8a，最低 Android 8.0。正式升级须沿用同一签名。真机 iPhone 需 iOS 16 起，按原工作流重签独立包名，更新时保留原签名身份和包名。新装、卸载或清除数据可能导致研究编号变化和本地原件丢失。