"""从官方服务读取固定版本的 iOS 构建依赖。"""
import concurrent.futures as futures
import hashlib
import json
import pathlib
import subprocess
import time

SIZE = 368421556
URL = 'https://dl.google.com/cpdc/20260727-225047/MediaPipeTasksCommon-1.0.0.tar.gz'
CHUNK = 4 * 1024 * 1024

def fetch(start):
    end = min(SIZE, start + CHUNK) - 1
    file = pathlib.Path('parts') / str(start)
    header = file.with_suffix('.head')
    for attempt in range(3):
        proc = subprocess.run(['curl', '-fsSL', '--connect-timeout', '12', '--max-time', '55',
                               '--max-filesize', str(end + 1 - start), '-D', str(header), '-o', str(file), '--range', f'{start}-{end}', URL])
        if not proc.returncode and file.stat().st_size == end + 1 - start:
            if f'content-range: bytes {start}-{end}/{SIZE}' in header.read_text(errors='replace').lower():
                print(f'{start}-{end} OK', flush=True)
                return file
        time.sleep(attempt + 1)
    raise RuntimeError(f'下载失败 {start}-{end}')

if __name__ == '__main__':
    pathlib.Path('parts').mkdir(exist_ok=True)
    # 规格文件与项目的 Podfile 同版本。直接读取两个固定规格，减少对可变索引的依赖。
    common = 'MediaPipeTasksCommon'
    vision = 'MediaPipeTasksVision'
    def fixed(url, name, expected):
        subprocess.run(['curl', '-fsSL', '--retry', '3', '--connect-timeout', '12',
                        '--max-time', '90', '-o', name, url], check=True)
        if hashlib.sha256(pathlib.Path(name).read_bytes()).hexdigest() != expected:
            raise RuntimeError('依赖摘要不符 ' + name)
    for name, prefix, spec_hash in [
        (common, 'a/4/f', '121f80a3cf879ed7bdfb2581fddcd22cda0be42ba43b5621acc02764d5cbd8c6'),
        (vision, '9/9/0', '476f8e89315be8985cb62f53ded8747ff22dc9c8007ff765e6d6849a44e61a66')
    ]:
        filename = f'{name}.podspec.json'
        fixed(f'https://raw.githubusercontent.com/CocoaPods/Specs/master/Specs/{prefix}/{name}/1.0.0/{filename}',
              filename, spec_hash)
    fixed('https://dl.google.com/cpdc/20260727-225049/MediaPipeTasksVision-1.0.0.tar.gz',
          vision+'-1.0.0.tar.gz', 'bd386a43caa40ae957e5f42907076c885992383e642188d64ed96dad5bbdcb76')
    dest = pathlib.Path(URL.split('/')[-1])
    common_sha = '952403622f5f331ccdc65a1931f5fc6a4c798bd129579fb8accc94c16aed8369'
    # 高速构建机优先一次完成，慢链路按范围重试。只交给链接器已校验的归档。
    result = subprocess.run(['curl', '-fsSL', '--connect-timeout', '12', '--max-time', '90',
                             '-o', str(dest), URL])
    if result.returncode or dest.stat().st_size != SIZE:
        with futures.ThreadPoolExecutor(max_workers=8) as pool:
            chunks = list(pool.map(fetch, range(0, SIZE, CHUNK)))
        with dest.open('wb') as out:
            for part in chunks:
                out.write(part.read_bytes())
    digest = hashlib.sha256()
    with dest.open('rb') as archive:
        for block in iter(lambda: archive.read(1024 * 1024), b''):
            digest.update(block)
    if digest.hexdigest() != common_sha:
        raise RuntimeError('公共框架摘要不符')
    for name in (common, vision):
        path = pathlib.Path(name + '.podspec.json')
        spec = json.loads(path.read_text())
        spec['source'] = {'http': pathlib.Path(name + '-1.0.0.tar.gz').resolve().as_uri()}
        path.write_text(json.dumps(spec))
    print('MediaPipe 依赖与固定摘要一致')
