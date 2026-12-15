"""Windows 和 CI 都可运行的跨平台工程检查，不代替 Xcode 编译。"""
from pathlib import Path
import hashlib
import json
import re
import sys
import plistlib
import wave
import xml.etree.ElementTree as ET

root = Path(__file__).resolve().parents[2]
errors = []
colors = (root / 'core/designsystem/src/main/java/com/zkyjss/eyeproject/core/designsystem/theme/Color.kt').read_text(encoding='utf-8')
def palette_of(block):
    return dict(re.findall(r'(\w+)\s*=\s*Color\(0xFF([0-9A-Fa-f]{6})\)', block))
dark = palette_of(colors.split('val DarkEyeColors = EyeColors(', 1)[1])
if not re.search(r'^val LightEyeColors = DarkEyeColors$', colors, re.M):
    errors.append('Android light compatibility API must reference the shared palette')
swift = (root / 'iosApp/Sources/EyeStyle.swift').read_text(encoding='utf-8')
# iOS 深浅模式的兼容入口都使用安卓同一套深咖啡令牌。
mapping = {'background':'appBackground','panel':'panelBackground','text':'textPrimary','secondary':'textSecondary','tertiary':'textTertiary',
    'surfaceVariant':'surfaceVariant','borderSubtle':'borderSubtle','glassEdgeTop':'cardBorder',
    'onPrimary':'onPrimary','heroStart':'heroStart','heroEnd':'heroEnd','primary':'primary','primarySoft':'primarySoft','brandStart':'brandStart','brandEnd':'brandEnd',
    'accent':'accent','warning':'warning','success':'success','danger':'danger','tooClose':'tooClose','tooFar':'tooFar',
    'buttonStart':'buttonStart','buttonEnd':'buttonEnd','flowStart':'flowStart','flowEnd':'flowEnd','onWarning':'onWarning','ice':'ice'}
for key, value in mapping.items():
    match = re.search(rf'static let {key} = dyn\(0x([0-9A-Fa-f]{{6}}), 0x([0-9A-Fa-f]{{6}})', swift)
    if match is None or any(part.upper() != dark[value].upper() for part in match.groups()):
        errors.append(f'iOS theme token drift: {key}')

# 离线页面与启动窗口使用相同的品牌色。
session_css = (root / 'shared/offline-assets/EyeOffline/session.css').read_text(encoding='utf-8')
web_colors = {'brand-base': 'appBackground', 'brand-surface': 'panelBackground', 'brand-control': 'surfaceVariant',
              'brand-edge': 'cardBorder', 'brand-orange': 'primary', 'brand-ink': 'onPrimary',
              'ui-text': 'textPrimary', 'brand-muted': 'textSecondary'}
for key, value in web_colors.items():
    match = re.search(rf'--{key}: #([0-9A-Fa-f]{{6}});', session_css)
    if not match or match[1].upper() != dark[value].upper():
        errors.append(f'Offline theme token drift: {key}')
window_colors = {node.attrib['name']: node.text for node in
                 ET.parse(root / 'core/designsystem/src/main/res/values/colors.xml').getroot()}
for key, value in {'eye_dark_background': 'appBackground', 'eye_warm_primary': 'primary',
                   'eye_warm_brand_start': 'brandStart'}.items():
    if window_colors.get(key, '').upper() != '#FF' + dark[value].upper():
        errors.append(f'Android window token drift: {key}')

# 棕色界面眼睛素材由两端打包同一份；空态资源同样必需。
for tone in ('amber', 'sage', 'rose', 'empty'):
    artwork = root / 'shared/artwork/res/drawable-nodpi' / ('load_eye_' + tone + '.png')
    data = artwork.read_bytes() if artwork.exists() else b''
    if len(data) < 26 or data[:8] != b'\x89PNG\r\n\x1a\n' or data[25] != 6:
        errors.append('Missing or invalid shared load artwork: ' + tone)
if '../shared/artwork/res/drawable-nodpi' not in (root / 'iosApp/project.yml').read_text(encoding='utf-8'):
    errors.append('iOS must bundle the shared load artwork')
if '../../shared/artwork/res' not in (root / 'core/designsystem/build.gradle.kts').read_text(encoding='utf-8'):
    errors.append('Android must bundle the shared load artwork')

model = root / 'core/camera/src/main/assets/face_landmarker.task'
# 数字字体由安卓资源目录与 iOS 工程共同引用，防止一端漏包后悄悄回退到系统字。
score_font = root / 'core/designsystem/src/main/res/font/nunito_black.ttf'
ios_project = (root / 'iosApp/project.yml').read_text(encoding='utf-8')
# 两端直接打包同一份爱科分镜，避免 iOS 缺图或退回已移除的协助者遮盖场景。
guide_images = root / 'shared/guide/res/drawable-nodpi'
for folder, name in (('guide', 'game_sprout_lake'), ('guide', 'game_moon_forest'), ('artwork', 'game_owl_valley')):
    background = root / 'shared' / folder / 'res/drawable-nodpi' / (name + '.jpg')
    jpeg = background.read_bytes() if background.is_file() else b''
    if not (jpeg.startswith(b'\xff\xd8\xff') and jpeg.endswith(b'\xff\xd9')):
        errors.append('游戏场景底图缺失或格式错误 ' + name)
for pose in ('open', 'blink', 'left', 'right', 'lighting_open', 'lighting_left', 'lighting_right', 'side_far', 'side_near'):
    image = guide_images / ('eyecho_guide_' + pose + '.png')
    png = image.read_bytes() if image.exists() else b''
    if len(png) < 26 or png[:8] != b'\x89PNG\r\n\x1a\n' or png[25] not in (2, 6):
        errors.append('Missing or invalid Eyecho guide image: ' + pose)
if '../shared/guide/res/drawable-nodpi' not in ios_project:
    errors.append('iOS must bundle the shared Eyecho guide images')
guide_loader = root / 'iosApp/Sources/EyechoGuideImage.swift'
if not guide_loader.exists() or 'UIImage(contentsOfFile:' not in guide_loader.read_text(encoding='utf-8'):
    errors.append('iOS must decode shared guide PNG files explicitly')
if not score_font.exists() or score_font.read_bytes()[:4] != b'\x00\x01\x00\x00':
    errors.append('Missing or invalid bundled score font')
if '../core/designsystem/src/main/res/font/nunito_black.ttf' not in ios_project or not re.search(r'UIAppFonts: \[[^\]]*nunito_black\.ttf',ios_project):
    errors.append('iOS must bundle and register the shared score font')
if not (root / 'core/designsystem/src/main/assets/fonts/OFL-Nunito.txt').exists() or '../core/designsystem/src/main/assets/fonts/OFL-Nunito.txt' not in ios_project:
    errors.append('Both platforms must bundle the score font license')
for name in ('eye_noto_regular.ttf','eye_noto_semibold.ttf'):
    font = root / 'core/designsystem/src/main/res/font' / name
    if not font.exists() or font.read_bytes()[:4] != b'\x00\x01\x00\x00' or name not in ios_project:
        errors.append('V16 shared text font missing: '+name)
if '../core/designsystem/src/main/assets/fonts/OFL-NotoSansSC.txt' not in ios_project:
    errors.append('V16 text font license missing from iOS resources')
expected = '64184e229b263107bc2b804c6625db1341ff2bb731874b0bcc2fe6544e0bc9ff'
if hashlib.sha256(model.read_bytes()).hexdigest() != expected:
    errors.append('MediaPipe model changed: review both platform fixtures and update model manifest')
versions = (root / 'gradle/libs.versions.toml').read_text(encoding='utf-8')
pod = (root / 'iosApp/Podfile').read_text(encoding='utf-8')
services_gradle = (root / 'feature/services/build.gradle.kts').read_text(encoding='utf-8')
if '../../shared/eye-networks' not in services_gradle:
    errors.append('安卓未接入共享眼位模型目录')
for name, digest in {
    'glint.onnx': '7b3dc7dea7bef9d2ae01df4a69cc3d57e4ff7cb223355505bd7018411b796f08',
    'iris.onnx': 'ee22aad6f583a27e70c94237bcd060790caff616a83916b41d7423e361bb0cc3',
}.items():
    path = root / 'shared/eye-networks' / name
    if f'../shared/eye-networks/{name}' not in ios_project or not path.is_file():
        errors.append('iOS 缺少眼位模型 ' + name)
    elif hashlib.sha256(path.read_bytes()).hexdigest() != digest:
        errors.append('眼位模型已改变，需复核实验对拍结果 ' + name)
for name in ('onnxruntime-c', 'onnxruntime-objc'):
    spec = f'Dependencies/{name}.podspec.json'
    version = json.loads((root / 'iosApp' / spec).read_text(encoding='utf-8'))['version']
    if spec not in pod or f'onnxruntime-android:{version}"' not in services_gradle:
        errors.append('双端 ONNX Runtime 依赖未对齐 ' + name)
android_sdk = re.search(r'^mediapipe = "([^"]+)"',versions,re.M).group(1)
ios_sdk = re.search(r"pod 'MediaPipeTasksVision', '([^']+)'",pod).group(1)
if android_sdk != ios_sdk:
    errors.append('MediaPipe SDK versions differ')

C_MACROS = {
    'ARG_MAX', 'CHILD_MAX', 'LINK_MAX', 'MAX_CANON', 'MAX_INPUT', 'NAME_MAX', 'NGROUPS_MAX', 'OPEN_MAX', 'PATH_MAX',
    'PIPE_BUF', 'LINE_MAX', 'RE_DUP_MAX', 'IOV_MAX', 'CHAR_BIT', 'CHAR_MAX', 'CHAR_MIN', 'INT_MAX', 'INT_MIN', 'LONG_MAX',
    'LONG_MIN', 'SHRT_MAX', 'UINT_MAX', 'BUFSIZ', 'EOF', 'FILENAME_MAX', 'TMP_MAX', 'NULL', 'TRUE', 'FALSE', 'YES', 'NO',
    'MAXPATHLEN', 'NBBY', 'DEBUG', 'NDEBUG', 'TARGET_OS_IOS', 'M_PI', 'M_E', 'INFINITY', 'NAN', 'HUGE_VAL',
    'EXIT_SUCCESS', 'EXIT_FAILURE', 'RAND_MAX', 'SIG_DFL', 'SIG_IGN', 'CLOCKS_PER_SEC', 'UINT8_MAX', 'INT32_MAX', 'INT64_MAX',
}
for path in (root / 'shared').rglob('*.kt'):
    if '/build/' in path.as_posix(): continue
    if 'commonMain' in path.parts:
        text = path.read_text(encoding='utf-8')
        if re.search(r'^import (android\.|java\.|javax\.)',text,re.M):
            errors.append('Platform dependency in common source: ' + str(path.relative_to(root)))
        # 导出到 iOS 框架的常量会写进 Objective-C 头文件，与苹果 SDK 的 C 宏同名就会被宏替换、头文件编译失败
        # （曾因 Chats.MAX_INPUT 撞上 <sys/syslimits.h> 的 MAX_INPUT）
        for name in set(re.findall(r'\bconst val ([A-Z][A-Z0-9_]*)\b', text)) & C_MACROS:
            errors.append('Constant name clashes with an Apple SDK C macro (' + name + '): ' + str(path.relative_to(root)))

# 独立实验只选用主 App 的部分源文件，共用相机及其手势分析类型必须一起编译。
lab_project = (root / 'experiments/CornealCodeLab/project.yml').read_text(encoding='utf-8')
for name in ('EyeCamera.swift', 'HandGestureAnalyzer.swift'):
    if f'- path: ../../iosApp/Sources/{name}' not in lab_project or not (root / 'iosApp/Sources' / name).is_file():
        errors.append('CornealCodeLab must compile shared camera source: ' + name)

sources = list((root / 'iosApp/Sources').glob('*.swift'))
if len(sources) < 6: errors.append('Missing iOS source files')
with (root / 'iosApp/Sources/PrivacyInfo.xcprivacy').open('rb') as stream:
    plistlib.load(stream)
icon = root / 'iosApp/Sources/Assets.xcassets/AppIcon.appiconset/AppIcon.png'
png = icon.read_bytes()
if png[:8] != b'\x89PNG\r\n\x1a\n' or int.from_bytes(png[16:20],'big') != 1024 or png[25] != 2:
    errors.append('iOS icon must be opaque RGB 1024px PNG')
for path in (root / 'scripts/ios').glob('*.sh'):
    if '\r' in path.read_text(encoding='utf-8'): errors.append('Shell script contains CRLF: ' + path.name)

feedback_source = root / 'shared/screening/src/commonMain/kotlin/com/zkyjss/eyeproject/feature/services/ScreeningFeedback.kt'
for name in set(re.findall(r'"(eye_[a-z]+)"', feedback_source.read_text(encoding='utf-8'))):
    path = root / 'shared/feedback/res/raw' / (name + '.wav')
    try:
        with wave.open(str(path)) as sound:
            if (sound.getnchannels(), sound.getsampwidth(), sound.getframerate()) != (1, 2, 22050) or sound.getnframes() / 22050 > 0.35:
                errors.append('Invalid short feedback sound: ' + name)
    except (OSError, wave.Error): errors.append('Missing feedback sound: ' + name)
# 护眼操与休息页的提示音：两端引用的音效都要在共用目录，格式同测试提示音
cue_names = set(re.findall(r'R\.raw\.(eye_[a-z]+)', (root / 'core/ui/src/main/java/com/zkyjss/eyeproject/core/ui/component/EyeCueSounds.kt').read_text(encoding='utf-8')))
cue_names |= set(re.findall(r'"(eye_[a-z]+)"', (root / 'iosApp/Sources/EyeSurfaces.swift').read_text(encoding='utf-8')))
if not cue_names: errors.append('No cue sounds found')
for name in sorted(cue_names):
    path = root / 'shared/feedback/res/raw' / (name + '.wav')
    try:
        with wave.open(str(path)) as sound:
            if (sound.getnchannels(), sound.getsampwidth(), sound.getframerate()) != (1, 2, 22050) or sound.getnframes() / 22050 > 0.35:
                errors.append('Invalid cue sound: ' + name)
    except (OSError, wave.Error): errors.append('Missing cue sound: ' + name)
for module in ('feature/services', 'core/ui'):
    if '../../shared/feedback/res' not in (root / module / 'build.gradle.kts').read_text(encoding='utf-8'):
        errors.append('Android sounds must use the shared asset directory: ' + module)
if '../shared/feedback/res/raw' not in (root / 'iosApp/project.yml').read_text(encoding='utf-8'):
    errors.append('iOS feedback sounds must use the shared asset directory')

# 代理说明：AGENTS.md 与 CLAUDE.md 必须完全一致（修改时两份一起改）
claude_md, agents_md = root / 'CLAUDE.md', root / 'AGENTS.md'
if not agents_md.exists() or agents_md.read_text(encoding='utf-8').replace(chr(13), '') != claude_md.read_text(encoding='utf-8').replace(chr(13), ''):
    errors.append('AGENTS.md and CLAUDE.md must have identical content')

# 只核对接手入口的本地文件链接，避免扫描历史图册、研究日志和其他工作树。
for entry in ('README.md', 'AGENTS.md', 'docs/README.md'):
    page = root / entry
    if not page.is_file():
        errors.append(f'缺少项目入口 {entry}')
        continue
    for link in re.findall(r'\]\(([^)]+)\)', page.read_text(encoding='utf-8')):
        target = link.partition('#')[0]
        if target and not re.match(r'^[a-zA-Z]+:|^//', target) and not (page.parent / target).exists():
            errors.append(f'{entry} 的本地链接失效 {link}')

if errors:
    sys.stderr.buffer.write(('\n'.join(errors) + '\n').encode('utf-8'))
    sys.exit(1)
print('Shared platform boundaries, theme tokens, model hash, SDK versions, iOS source inventory and agent docs passed.')
