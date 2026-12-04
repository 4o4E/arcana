// Populate an isolated Windows runtime from the official Minecraft and Fabric manifests.
import {copyFile, mkdir, readFile, writeFile} from 'node:fs/promises';
import {createHash} from 'node:crypto';
import {basename, dirname, relative, resolve} from 'node:path';

const [work, gradle] = process.argv.slice(2);
if (!work) throw Error('Usage: node prepare_spell_runtime.mjs <runtime-dir> [Gradle caches dir]');
const root = resolve(work);
const version = '26.3', loader = '0.20.1';
const signal = () => AbortSignal.timeout(45000);
async function request(url) {
    const reply = await fetch(url, {signal: signal()});
    if (!reply.ok) throw Error(`${url}: HTTP ${reply.status}`);
    return reply;
}

async function copyVerified(path, download, from) {
    const valid = b => (download.size === undefined || b.length === download.size)
        && (!download.sha1 || createHash('sha1').update(b).digest('hex') === download.sha1);
    if (download.sha1 && await readFile(path).then(valid, e => {if (e.code !== 'ENOENT') throw e; return false;})) return;
    await mkdir(dirname(path), {recursive: true});
    if (from && await readFile(from).then(valid, e => {if (e.code !== 'ENOENT') throw e; return false;})) {
        await copyFile(from, path);
    } else {
        const b = Buffer.from(await (await request(download.url)).arrayBuffer());
        if (!valid(b)) throw Error(`Download failed digest or size check: ${download.url}`);
        await writeFile(path, b);
    }
}

const manifest = await (await request('https://piston-meta.mojang.com/mc/game/version_manifest_v2.json')).json();
const release = manifest.versions.find(row => row.id === version);
const install = resolve(root, 'install');
const versionFile = resolve(install, 'versions', version, `${version}.json`);
await copyVerified(versionFile, release, gradle && resolve(gradle, 'fabric-loom', version, 'mojang_minecraft_info.json'));
const meta = JSON.parse(await readFile(versionFile, 'utf8'));
const profile = await (await request(`https://meta.fabricmc.net/v2/versions/loader/${version}/${loader}/profile/json`)).json();
const asset = meta.assetIndex;
await copyVerified(resolve(install, `assets/indexes/${asset.id}.json`), asset);
const index = JSON.parse(await readFile(resolve(install, `assets/indexes/${asset.id}.json`), 'utf8'));
const classpath = [], tasks = [];
function add(suffix, download, cached) {
    const path = resolve(install, suffix);
    classpath.push(relative(root, path));
    tasks.push(() => copyVerified(path, download, cached));
}
function ruleMatches(rule) {
    return !rule.os || rule.os.name === 'windows' && (!rule.os.arch || rule.os.arch === 'x86_64');
}
for (const lib of meta.libraries) {
    if (lib.rules && !lib.rules.reduce((allowed, rule) => ruleMatches(rule) ? rule.action === 'allow' : allowed, false)) continue;
    const [group, name, v, classifier] = lib.name.split(':');
    if (classifier && classifier !== 'natives-windows') continue;
    const file = lib.downloads.artifact;
    if (file) add(`libraries/${file.path}`, file, gradle && resolve(gradle, 'modules-2/files-2.1', group, name, v, file.sha1, basename(file.path)));
}
for (const lib of profile.libraries) {
    const [group, name, v] = lib.name.split(':');
    const suffix = `${group.replaceAll('.', '/')}/${name}/${v}/${name}-${v}.jar`;
    const url = lib.url + suffix;
    const sha1 = lib.sha1 || (await (await request(url + '.sha1')).text()).trim();
    if (!/^[a-f0-9]{40}$/.test(sha1)) throw Error(`Invalid Fabric checksum: ${url}`);
    add(`libraries/${suffix}`, {...lib, url, sha1}, gradle && resolve(gradle, 'modules-2/files-2.1', group, name, v, sha1, basename(suffix)));
}
add(`versions/${version}/${version}.jar`, meta.downloads.client, gradle && resolve(gradle, 'fabric-loom', version, 'minecraft-client.jar'));
// Only the display language and assets needed for silent footage. The Arcana JAR carries its own resources.
for (const [name, object] of Object.entries(index.objects)) {
    if (name.includes('/sounds/') || name.includes('/lang/') && !/\/(zh_cn|en_us)\.json$/.test(name)) continue;
    const key = `${object.hash.slice(0, 2)}/${object.hash}`;
    tasks.push(() => copyVerified(resolve(install, `assets/objects/${key}`),
        {url: `https://resources.download.minecraft.net/${key}`, sha1: object.hash, size: object.size},
        gradle && resolve(gradle, 'fabric-loom/assets/objects', key)));
}
let cursor = 0;
await Promise.all(Array.from({length: 12}, async () => {
    while (cursor < tasks.length) await tasks[cursor++]();
}));
await writeFile(resolve(root, 'classpath.json'), JSON.stringify({assetIndex: asset.id, files: classpath}));
console.log(`Verified ${classpath.length} client libraries and game JAR in ${root}`);
