import fs from 'node:fs/promises';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {execFile, spawn} from 'node:child_process';
import {promisify} from 'node:util';
import {fileURLToPath, pathToFileURL} from 'node:url';

const execute = promisify(execFile);
const components = {
    core: {remote: 'https://github.com/QuanhuZeYu/Qz-UILib-Core.git', java: 21, task: 'publishWorkspace'},
    platform: {remote: 'https://github.com/QuanhuZeYu/Qz-UILib-Platform.git', java: 21, task: 'publishWorkspace'},
    minecraft: {remote: 'https://github.com/QuanhuZeYu/Qz-UILib.git', java: 25, task: 'publishMinecraftDevelopmentPublicationToCompatWorkspaceRepository'}
};
const developmentVersion = /^([0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z][0-9A-Za-z.-]*)?)-([1-9][0-9]*)-g([0-9a-f]{7,40})$/;

async function properties(cwd) {
    const text = await fs.readFile(path.join(cwd, 'gradle.properties'), 'utf8');
    const result = {};
    for (const line of text.split(/\r?\n/)) {
        const match = line.match(/^\s*([^#!\s=:]+)\s*[=:]\s*(.*?)\s*$/);
        if (match) result[match[1]] = match[2];
    }
    return result;
}

function groupFor(version) {
    return Number(version.split('.')[0]) >= 5 ? 'asia.quanhuzeyu.uilib' : 'club.heiqi.uilib';
}
function digest(content) {
    return createHash('sha256').update(content).digest('hex');
}
async function git(cwd, args) {
    const result = await execute('git', args, {cwd, encoding: 'utf8', windowsHide: true, maxBuffer: 16 * 1024 * 1024});
    return result.stdout.trim();
}

async function inventory(directory, relative = '') {
    const result = [];
    const entries = await fs.readdir(path.join(directory, relative), {withFileTypes: true});
    entries.sort((left, right) => left.name.localeCompare(right.name));
    for (const entry of entries) {
        const name = path.posix.join(relative, entry.name);
        if (entry.isDirectory()) {
            result.push(...await inventory(directory, name));
        } else if (entry.isFile()) {
            const content = await fs.readFile(path.join(directory, name));
            result.push({name, sha256: digest(content)});
        } else {
            throw new Error('Maven 基线只允许普通文件：' + name);
        }
    }
    return result;
}

async function exists(file) {
    try {
        await fs.access(file);
        return true;
    } catch (error) {
        if (error.code === 'ENOENT') return false;
        throw error;
    }
}

function requiredArtifacts(selected) {
    const result = [];
    function publication(component, module, classifiers) {
        const {group, version} = selected[component];
        const base = group.replaceAll('.', '/') + '/' + module + '/' + version + '/' + module + '-' + version;
        result.push(base + '.pom');
        for (const classifier of classifiers) result.push(base + (classifier ? '-' + classifier : '') + '.jar');
    }
    if (selected.core) {
        publication('core', 'core', ['', 'java8', 'development', 'development-java8']);
    }
    if (selected.platform) {
        for (const module of ['font-adapter', 'gl-renderer', 'lwjgl2-adapter', 'lwjgl3-adapter', 'media-adapter']) {
            publication('platform', module, ['', 'java8']);
        }
    }
    if (selected.minecraft) publication('minecraft', 'minecraft-host', ['development-java8']);
    return result;
}

async function checkArtifacts(repository, selected) {
    for (const name of requiredArtifacts(selected)) {
        const stat = await fs.stat(path.join(repository, name));
        if (!stat.isFile() || stat.size === 0) throw new Error('Maven 基线产物为空或无效：' + name);
    }
}

async function runGradle(cwd, java, args, capture = false) {
    const command = ['-Dfile.encoding=UTF-8', '-cp', 'gradle/wrapper/gradle-wrapper.jar', 'org.gradle.wrapper.GradleWrapperMain', ...args];
    const env = {...process.env};
    // Java8 路径和 Forge 下载沿用工作站 wrapper 的 UTF-8 与 User-Agent 约定。
    if (process.platform === 'win32') {
        const options = env.JAVA_TOOL_OPTIONS ?? '';
        const defaults = [['sun.jnu.encoding', 'UTF-8'], ['http.agent', 'Mozilla/5.0']]
            .filter(([name]) => !options.includes('-D' + name + '='))
            .map(([name, value]) => '-D' + name + '=' + value);
        env.JAVA_TOOL_OPTIONS = [options, ...defaults].filter(Boolean).join(' ');
    }
    if (java !== 'java') env.JAVA_HOME = path.dirname(path.dirname(java));
    if (capture) {
        const result = await execute(java, command, {cwd, env, encoding: 'utf8', windowsHide: true, maxBuffer: 16 * 1024 * 1024});
        return result.stdout;
    }
    await new Promise((resolve, reject) => {
        const child = spawn(java, command, {cwd, env, windowsHide: true, stdio: 'inherit'});
        child.once('error', reject);
        child.once('exit', (code, signal) => {
            if (code === 0) resolve();
            else reject(new Error('基线 Gradle 构建失败：' + cwd + '，退出码 ' + code + (signal ? '，信号 ' + signal : '')));
        });
    });
}

function defaultJava(major) {
    const home = process.env['UILIB_JDK' + major] ?? process.env['JAVA_HOME_' + major + '_X64'] ?? process.env['JAVA_HOME_' + major];
    return home ? path.join(home, 'bin', process.platform === 'win32' ? 'java.exe' : 'java') : 'java';
}

/** 独立基线只消费已提交的精确坐标；本地 source 只作 Git 对象源，不读取其工作区。
 * 调用方负责普通 CI 与显式仓的入口选择；显式调用 API 可用于本地复现。
 * dryRun 只打印计划并返回预期目录，不创建检出或可复用收据。
 */
export async function prepareBaseline({cwd, repository, sources = {}, javaFor = defaultJava, offline = false, offlineScript, dryRun = false}) {
    if (!path.isAbsolute(cwd)) throw new Error('cwd 必须是消费仓绝对路径');
    if (!repository) throw new Error('需要独立基线目录 repository');
    const declared = await properties(cwd);
    if (declared.uilibRepository || declared.uilibHostRepository) return null;
    const versions = {core: declared.uilibCoreVersion, platform: declared.uilibPlatformVersion, minecraft: declared.uilibHostVersion ?? declared.uilibVersion};
    const entries = Object.entries(versions).filter(([, version]) => version);
    if (entries.some(([, version]) => version.includes('-dirty'))) throw new Error('独立基线需要干净 Git 坐标，请先提交并更新依赖声明');
    if (!entries.some(([, version]) => developmentVersion.test(version))) return null;
    if (entries.some(([, version]) => !developmentVersion.test(version))) throw new Error('本轮独立基线需要统一使用精确 Git 开发坐标，不能混合发行或浮动版本');
    if (versions.platform && !versions.core) throw new Error('Platform 基线缺少 uilibCoreVersion');
    if (versions.minecraft && (!versions.core || !versions.platform)) throw new Error('Minecraft 基线缺少 Core 或 Platform 明确坐标');
    const selected = {};
    for (const [name, version] of entries) {
        const groupProperty = name === 'minecraft' ? 'uilibHostGroup' : name === 'core' ? 'uilibCoreGroup' : 'uilibPlatformGroup';
        selected[name] = {version, group: declared[groupProperty] ?? declared.uilibGroup ?? groupFor(version)};
    }
    const recipe = {format: 2, selected};
    // 缩短 Windows 检出路径；完整 recipe 仍随收据逐项核对，冲突时拒绝复用。
    const key = digest(JSON.stringify(recipe)).slice(0, 20);
    const root = path.resolve(cwd, repository, key);
    const maven = path.join(root, 'maven');
    const receipt = path.join(root, 'complete.json');
    if (dryRun) {
        console.log('独立基线计划：' + JSON.stringify({repository: maven, selected}));
        return maven;
    }
    if (await exists(root)) {
        if (!await exists(receipt)) throw new Error('基线目录未完成或正在构建，请保留排障并另选 repository：' + root);
        const completed = JSON.parse(await fs.readFile(receipt, 'utf8'));
        if (JSON.stringify(completed.recipe) !== JSON.stringify(recipe)) throw new Error('基线收据与请求不符：' + root);
        await checkArtifacts(maven, selected);
        const actual = await inventory(maven);
        if (JSON.stringify(completed.files) !== JSON.stringify(actual)) throw new Error('基线 Maven 文件已变化：' + root);
        return maven;
    }
    await git(cwd, ['--version']);
    await fs.mkdir(path.dirname(root), {recursive: true});
    // 每次只清理自己创建的 staging；成功后仅把 Maven 与收据原子发布到缓存。
    const staging = await fs.mkdtemp(path.join(path.dirname(root), key + '.tmp-'));
    const stagedMaven = path.join(staging, 'maven');
    const checkouts = path.join(staging, 'sources');
    try {
        await fs.mkdir(stagedMaven);
        await fs.mkdir(checkouts);
        const revisions = {};
        for (const [name, coordinate] of Object.entries(selected)) {
            const definition = components[name];
            const checkout = path.join(checkouts, name);
            const source = sources[name];
            if (source && !path.isAbsolute(source)) throw new Error('source 必须是 Git 根绝对路径：' + name);
            if (offline && !source) throw new Error('离线基线需要本地 Git 对象源：' + name);
            if (source) {
                const top = await git(source, ['rev-parse', '--show-toplevel']);
                if (await fs.realpath(top) !== await fs.realpath(source)) throw new Error('source 不是 Git 根：' + source);
            }
            await git(staging, ['-c', 'core.longpaths=true', 'clone', '--no-checkout', '--no-local', source ?? definition.remote, checkout]);
            const suffix = coordinate.version.match(developmentVersion)[3];
            const revision = await git(checkout, ['rev-parse', '--verify', suffix + '^{commit}']);
            if (!revision.startsWith(suffix)) throw new Error('Git 提交与版本后缀不符：' + coordinate.version);
            await git(checkout, ['-c', 'core.longpaths=true', 'checkout', '--detach', revision]);
            if (await git(checkout, ['status', '--porcelain=v1', '--untracked-files=normal'])) throw new Error('基线检出不干净：' + checkout);
            const java = await javaFor(definition.java);
            const repositoryUri = pathToFileURL(stagedMaven + path.sep).href;
            const common = ['--no-daemon', '--console=plain', '--no-configuration-cache', '--max-workers=1', '-PqzDeclared=true', '-PgitVersionRoot=' + checkout,
                '-PuilibRepository=' + repositoryUri, '-PuilibPublicationRepository=' + repositoryUri, '-PuilibGroup=' + coordinate.group];
            if (offline) common.push('--offline');
            if (offline && name === 'minecraft' && offlineScript) {
                if (!path.isAbsolute(offlineScript)) throw new Error('offlineScript 必须是绝对路径');
                common.push('--init-script', offlineScript);
            }
            if (name !== 'core') common.push('-PuilibCoreVersion=' + selected.core.version, '-PuilibCoreGroup=' + selected.core.group);
            if (name === 'minecraft') common.push('-PuilibPlatformVersion=' + selected.platform.version, '-PuilibPlatformGroup=' + selected.platform.group);
            const information = await runGradle(checkout, java, [...common, 'versionInfo'], true);
            const match = information.match(/^QZ_VERSION_INFO=(.+)$/m);
            if (!match) throw new Error('基线 versionInfo 缺少 QZ_VERSION_INFO：' + name);
            const info = JSON.parse(match[1]);
            if (info.version !== coordinate.version || info.revision !== revision || info.dirty !== false) {
                throw new Error('真实 Git 版本与声明不符：' + name + '，' + JSON.stringify(info));
            }
            await runGradle(checkout, java, [...common, definition.task]);
            if (await git(checkout, ['status', '--porcelain=v1', '--untracked-files=normal'])) throw new Error('基线构建改变了检出源码：' + name);
            revisions[name] = revision;
        }
        await checkArtifacts(stagedMaven, selected);
        const files = await inventory(stagedMaven);
        await fs.writeFile(path.join(staging, 'complete.json'), JSON.stringify({recipe, revisions, files}, null, 2) + '\n', {flag: 'wx'});
        await fs.rm(checkouts, {recursive: true, force: true});
        if (await exists(root)) throw new Error('基线缓存已存在，请重试复用：' + root);
        await fs.rename(staging, root);
        return maven;
    } finally {
        await fs.rm(staging, {recursive: true, force: true});
    }
}

async function main() {
    const args = process.argv.slice(2);
    let repository;
    for (let index = 0; index < args.length; index += 1) {
        if (args[index] !== '--repository' || repository || !args[index + 1]) {
            throw new Error('用法：node tools/uilib-baseline.mjs --repository <独立基线目录>');
        }
        repository = args[index + 1];
        index += 1;
    }
    if (!repository) throw new Error('需要 --repository <独立基线目录>');
    const external = process.env.UILIB_REPOSITORY || process.env.UILIB_HOST_REPOSITORY || process.env.ORG_GRADLE_PROJECT_uilibRepository || process.env.ORG_GRADLE_PROJECT_uilibHostRepository;
    const release = process.env.GITHUB_REF_TYPE === 'tag' || process.env.GITHUB_REF?.startsWith('refs/tags/');
    const directory = external || release ? null : await prepareBaseline({cwd: process.cwd(), repository});
    console.log('QZ_BASELINE_REPOSITORY=' + (directory ? pathToFileURL(directory + path.sep).href : ''));
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
    main().catch(error => {
        console.error(error.message);
        process.exitCode = 1;
    });
}
