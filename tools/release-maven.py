"""按消费仓声明恢复公开 Maven ZIP，独立于本地联调和发布目录。"""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import shutil
import sys
import tempfile
from urllib.request import Request, urlopen
from zipfile import BadZipFile, ZipFile


# 仓名、发布附件和 Maven 模块名是三个不同的标识。
MODULES = {
    'architect': (
        ('architectCoreVersion', 'Qz-Architect', 'core', 'core', ''),
        ('architectHostVersion', 'Qz-Architect-Minecraft', 'minecraft', 'minecraft-host', '-development-java8'),
    ),
    'uilib': (
        ('uilibCoreVersion', 'Qz-UILib-Core', 'core', 'core', '-java8'),
        ('uilibPlatformVersion', 'Qz-UILib-Platform', 'platform', 'font-adapter', '-java8'),
        ('uilibHostVersion', 'Qz-UILib', 'minecraft', 'minecraft-host', '-development-java8'),
    ),
}


def releases(properties, family, overrides):
    text = properties.read_text(encoding='utf-8')
    values = dict(re.findall(r'^\s*([^#!\s=:]+)\s*[=:]\s*(\S+)', text, re.M))
    values.update(overrides)
    fallback = values.get('uilibVersion') if family == 'uilib' else None
    for key, repo, component, module, classifier in MODULES[family]:
        version = values.get(key, fallback)
        if not version:
            continue
        if not re.fullmatch(r'\d+\.\d+\.\d+(?:-(?:alpha|beta|rc)[.-]?\d+)?', version):
            raise ValueError(f'{key}={version} 没有标准发行坐标，请显式提供对应 Maven 仓库')
        asset = f'qz-{family}-{component}-{version}-maven.zip'
        yield dict(repo=repo, version=version, asset=asset, module=module, classifier=classifier)


def fingerprint(file):
    digest = hashlib.sha256()
    with file.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(chunk)
    return digest.hexdigest()


def inventory(repository):
    return {entry.relative_to(repository).as_posix(): fingerprint(entry)
            for entry in sorted(repository.rglob('*')) if entry.is_file()}


def unpack(archive, repository, family, release):
    version = release['version']
    group = f'asia/quanhuzeyu/{family}'
    module = release['module']
    stem = f'{group}/{module}/{version}/{module}-{version}'
    required = {stem + '.pom', stem + release['classifier'] + '.jar'}
    with ZipFile(archive) as source:
        # 只取声明的坐标版本。可变的 maven-metadata.xml 不参与精确版本解析。
        for entry in source.infolist():
            if entry.is_dir():
                continue
            name = entry.filename
            parts = PurePosixPath(name).parts
            if not name.startswith(group + '/') or '..' in parts or '\\' in name or ':' in name:
                raise ValueError('Maven ZIP 路径无效：' + name)
            if len(parts) == 5 and parts[-1].startswith('maven-metadata.xml'):
                continue
            if len(parts) != 6 or parts[-2] != version or not parts[-1].startswith(parts[-3] + '-' + version):
                raise ValueError('Maven ZIP 坐标不匹配：' + name)
            destination = repository.joinpath(*parts)
            destination.parent.mkdir(parents=True, exist_ok=True)
            with source.open(entry) as incoming, destination.open('xb') as output:
                shutil.copyfileobj(incoming, output)
            if entry.file_size:
                required.discard(name)
    if required:
        raise ValueError('发行包缺少完整的 Maven 接口：' + ', '.join(sorted(required)))


def restore(cache, family, coordinates, offline, dry_run):
    recipe = {'family': family, 'releases': coordinates}
    key = hashlib.sha256(json.dumps(recipe, sort_keys=True).encode()).hexdigest()[:20]
    target = cache / key
    repository = target / 'maven'
    if dry_run:
        return repository
    if target.exists():
        try:
            receipt = json.loads((target / 'complete.json').read_text(encoding='utf-8'))
            if receipt['recipe'] != recipe or not receipt['files'] or inventory(repository) != receipt['files']:
                raise ValueError('清单或文件摘要不匹配')
        except (OSError, KeyError, TypeError, ValueError) as error:
            raise ValueError(f'发行基线不完整：{target}（{error}）。请移开这个目录并联网重试，或指定完整 Maven 仓库') from error
        return repository
    if offline:
        names = ', '.join(release['asset'] for release in coordinates)
        raise ValueError('本地缺少发行基线，请先联网构建或指定已有 Maven 仓库：' + names)
    cache.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=cache) as folder:
        pending = Path(folder) / 'pending'
        pending.mkdir()
        archives = {}
        for release in coordinates:
            asset = release['asset']
            url = f"https://github.com/QuanhuZeYu/{release['repo']}/releases/download/{release['version']}/{asset}"
            archive = Path(folder) / asset
            request = Request(url, headers={'User-Agent': 'Qz-Ecosystem'})
            try:
                with urlopen(request, timeout=120) as response, archive.open('xb') as output:
                    shutil.copyfileobj(response, output)
            except OSError as error:
                raise RuntimeError(f'无法下载 {url}，{error}') from error
            archives[asset] = fingerprint(archive)
            unpack(archive, pending / 'maven', family, release)
        record = dict(recipe=recipe, archives=archives, files=inventory(pending / 'maven'))
        (pending / 'complete.json').write_text(json.dumps(record, indent=2) + '\n', encoding='utf-8')
        try:
            pending.rename(target)
        except OSError:
            if not target.is_dir():
                raise
            # 并发任务先完成时，按正常复用流程核实对方的产物。
            return restore(cache, family, coordinates, True, False)
    return repository


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('family', choices=MODULES)
    parser.add_argument('properties', type=Path)
    parser.add_argument('cache', type=Path)
    parser.add_argument('--offline', action='store_true')
    parser.add_argument('--dry-run', action='store_true')
    parser.add_argument('--core-version')
    parser.add_argument('--platform-version')
    parser.add_argument('--host-version')
    args = parser.parse_args()
    if args.platform_version and args.family != 'uilib':
        parser.error('Platform 版本只适用于 UILib')
    overrides = {args.family + part + 'Version': value for part, value in (
        ('Core', args.core_version), ('Platform', args.platform_version), ('Host', args.host_version)) if value}
    selected = list(releases(args.properties, args.family, overrides))
    if selected:
        print(restore(args.cache.resolve(), args.family, selected, args.offline, args.dry_run))


if __name__ == '__main__':
    try:
        main()
    except (OSError, RuntimeError, BadZipFile, ValueError, KeyError) as error:
        sys.exit('准备发行 Maven 仓库失败：' + str(error))
