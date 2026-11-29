// Recreate the release asset from its exact per-item manifest. No app runtime uses this script.
import { createHash } from "node:crypto";
import { readFile, writeFile } from "node:fs/promises";

const [indexPath, outputPath] = process.argv.slice(2);
if (!indexPath || !outputPath) {
  throw new Error("Usage: node scripts/rebuild_regular_sticker_pack.mjs <index-v1.json> <new-output.gzst>");
}
const index = JSON.parse(await readFile(indexPath, "utf8"));
if (index.schema !== "gz-regular-stickers-1" || index.id !== "fluent-3d-v1" ||
    index.source.repository !== "https://github.com/microsoft/fluentui-emoji" ||
    index.source.commit !== "1ffb34c752ecf5d402f04cfb4b392c77f57c54bc" ||
    index.source.license !== "MIT" || index.artwork.length !== 500 || index.bytes !== 16_401_054) {
  throw new Error("The supplied index does not match the approved sticker release.");
}

const hash = (alg, bytes) => createHash(alg).update(bytes).digest("hex");
const gitHash = bytes => hash("sha1", Buffer.concat([Buffer.from("blob " + bytes.length + "\0"), bytes]));
const sourcePath = path => path.split("/").map(encodeURIComponent).join("/");
const origin = "https://raw.githubusercontent.com/microsoft/fluentui-emoji/" + index.source.commit + "/";
const approvedSha = "57bc0947397650ff3b8a75cee93ef147b13056450d7e37c445293a050ef28bcf";
const output = Buffer.alloc(index.bytes);
Buffer.from([71, 90, 83, 84, 1, 0, 0, 0]).copy(output);
let expectedOffset = 8;
const used = new Set();
for (const item of index.artwork) {
  if (!/^assets\/[^/]+\/3D\/[^/]+\.png$/.test(item.sourcePath) ||
      item.sourcePath.split("/").some(segment => segment === "." || segment === "..") ||
      item.sourcePath.includes("\\") || !Number.isInteger(item.length) || item.length < 1 || item.length > 65_536 ||
      item.offset !== expectedOffset || expectedOffset + item.length > output.length || used.has(item.id)) {
    throw new Error("Invalid sticker manifest row " + item.id);
  }
  used.add(item.id);
  expectedOffset += item.length;
}
if (expectedOffset !== output.length) throw new Error("Incomplete sticker manifest.");

let cursor = 0;
await Promise.all(Array.from({ length: 8 }, async () => {
  while (cursor < index.artwork.length) {
    const item = index.artwork[cursor++];
    const response = await fetch(origin + sourcePath(item.sourcePath));
    if (!response.ok) throw new Error("Unavailable source sticker " + item.id);
    if (Number(response.headers.get("content-length")) > 65_536) throw new Error("Oversized source sticker " + item.id);
    const chunks = [];
    let received = 0;
    for await (const block of response.body) {
      received += block.length;
      if (received > item.length) throw new Error("Oversized sticker " + item.id);
      chunks.push(block);
    }
    const png = Buffer.concat(chunks);
    if (png.length !== item.length || hash("sha256", png) !== item.sha256 || gitHash(png) !== item.sourceGitBlob) {
      throw new Error("Artwork verification failed for " + item.id);
    }
    png.copy(output, item.offset);
  }
}));
if (hash("sha256", output) !== approvedSha || index.sha256 !== approvedSha) {
  throw new Error("The package failed its exact SHA-256.");
}
await writeFile(outputPath, output, { flag: "wx" });
console.log(output.length + " bytes, SHA-256 " + approvedSha);
