#!/usr/bin/env node
// GitHub 发布只处理已构建的资产。将动态证据写入 Actions，正文始终采用审核过的静态说明。
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { appendFileSync, createReadStream, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { parseArgs } from 'node:util';

const args = ['repo', 'tag', 'version', 'title', 'changelog', 'commit', 'tag-object'];
const { values } = parseArgs({
    options: {
        ...Object.fromEntries(args.map(name => [name, { type: 'string' }])),
        asset: { type: 'string', multiple: true }
    }
});
const { repo, tag, version, title, changelog, commit } = values;
const tagObject = values['tag-object'];
const binding = Boolean(commit || tagObject);
const command = process.env.QZ_GH_BIN ? JSON.parse(process.env.QZ_GH_BIN) : ['gh'];
const common = [tag, '--repo', repo];

function check(ok, message) {
    if (!ok) throw new Error(message);
}

function gh(args, allowMissing = false) {
    const result = spawnSync(command[0], [...command.slice(1), ...args], { encoding: 'utf8' });
    if (result.error) throw result.error;
    if (result.status !== 0) {
        if (allowMissing && /release not found|HTTP 404\b/i.test(result.stderr)) return null;
        if (args[0] === 'auth') throw new Error('GitHub CLI 未通过认证');
        throw new Error(`${args[0]} ${args[1]} 失败：${result.stderr.trim()}`);
    }
    return result.stdout.trim();
}

function verifyTag() {
    const ref = JSON.parse(gh(['api', `repos/${repo}/git/ref/tags/${tag}`]));
    check(ref.object.type === 'tag' && ref.object.sha === tagObject, '远端附注标签已变化');
    const annotated = JSON.parse(gh(['api', `repos/${repo}/git/tags/${tagObject}`]));
    check(annotated.object.type === 'commit' && annotated.object.sha === commit, '标签与构建提交不符');
}

async function fingerprint(file) {
    const hash = createHash('sha256');
    let size = 0;
    for await (const bytes of createReadStream(file)) {
        hash.update(bytes);
        size += bytes.length;
    }
    check(size, `空资产：${file}`);
    return { file, name: basename(file), size, digest: 'sha256:' + hash.digest('hex') };
}

function note(line) {
    console.log(line);
    if (process.env.GITHUB_STEP_SUMMARY) {
        appendFileSync(process.env.GITHUB_STEP_SUMMARY, line + '\n');
    }
}

function releaseInfo() {
    const data = gh(['release', 'view', ...common, '--json', 'databaseId,tagName'], true);
    if (data === null) return null;
    if (!binding) return { assets: [] };
    const release = JSON.parse(data);
    check(release.tagName === tag && release.databaseId, '已存在的 Release 与目标标签不符');
    const result = JSON.parse(gh(['api', `repos/${repo}/releases/${release.databaseId}`]));
    if (/^[a-f0-9]{40}$/i.test(result.target_commitish)) {
        check(result.target_commitish === commit, '既有 Release 指向其他提交');
    }
    return result;
}

async function publish() {
    const match = /^v?\d+\.\d+\.\d+(?:[.-](alpha|beta|rc)[.-]?\d+)?$/.exec(tag);
    check(match && tag.replace(/^v/, '') === version, '标签格式错误或与构建版本不一致');
    check(repo && title && changelog && values.asset?.length, '缺少目标仓库、标题、发布说明或资产');
    check(binding || process.env.QZ_GH_BIN, '实际发布必须提供构建提交和标签对象');
    if (binding) {
        check(repo === process.env.GITHUB_REPOSITORY, '发布目标不属于当前工作流');
        check(/^[a-f0-9]{40}$/.test(commit) && /^[a-f0-9]{40}$/.test(tagObject), '未提供精确构建提交和附注标签');
        check(basename(changelog) === `${tag}.md`, `静态说明与 ${tag} 不符`);
    }
    const notes = readFileSync(changelog, 'utf8').trimEnd();
    check(notes.trim(), '静态说明为空');
    const assets = [];
    for (const file of values.asset) {
        const asset = await fingerprint(file);
        check(!assets.some(a => a.name === asset.name), '同名资产：' + asset.name);
        assets.push(asset);
    }
    gh(['auth', 'status']);
    if (binding) verifyTag();
    const prerelease = Boolean(match[1]);
    const temp = mkdtempSync(join(tmpdir(), 'qz-release-'));
    const body = join(temp, 'notes.md');
    try {
        writeFileSync(body, notes + '\n');
        const fields = ['--title', title, '--notes-file', body];
        const current = releaseInfo();
        if (!current) {
            // 既有标签已校验；再传历史提交作为 --target 可能触发额外权限校验。
            gh(['release', 'create', ...common, '--verify-tag', '--draft', '--latest=false',
                ...fields, ...(prerelease ? ['--prerelease'] : [])]);
        }
        // 同一运行重试时，已上传且摘要一致的附件直接复用，不下架现有版本。
        const pending = assets.filter(local => !current?.assets.some(remote =>
            remote.name === local.name && remote.state === 'uploaded' && remote.digest === local.digest));
        if (pending.length) {
            if (binding && current) {
                const conflict = pending.find(file => current.assets.some(item => item.name === file.name));
                check(!conflict, `保留同名附件，请核对状态和摘要：${conflict?.name}`);
            }
            gh(['release', 'upload', ...common, ...pending.map(item => item.file)]);
        }
        if (binding) {
            verifyTag();
            const uploaded = releaseInfo();
            for (const item of assets) {
                const remote = uploaded?.assets.find(asset => asset.name === item.name);
                check(remote?.state === 'uploaded' && remote.size === item.size
                    && remote.digest === item.digest, `远端资产校验失败：${item.name}`);
            }
        }
        gh(['release', 'edit', ...common, ...fields, `--prerelease=${prerelease}`, `--latest=${!prerelease}`, '--draft=false']);
        if (binding) {
            const result = releaseInfo();
            check(result && !result.draft && result.prerelease === prerelease
                && result.body.replaceAll('\r\n', '\n').trimEnd() === notes.replaceAll('\r\n', '\n'), '发布状态或正文回读不符');
            note(`### [${repo} ${tag}](${result.html_url})`);
            note(`提交 ${commit}，标签对象 ${tagObject}。`);
        }
        note(`资产 ${assets.length} 项，本次上传 ${pending.length} 项。`);
        for (const { name, digest } of assets) note(`- ${name}：${digest}`);
    } finally {
        rmSync(temp, { recursive: true, force: true });
    }
}

publish().catch(error => {
    note('发布失败：' + error.message);
    process.exitCode = 1;
});
