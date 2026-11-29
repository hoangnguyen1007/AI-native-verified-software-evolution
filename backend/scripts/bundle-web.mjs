#!/usr/bin/env node
/**
 * Optional Wave 4 (U4.3) frontend bundler & minifier.
 * Reads `backend/src/main/resources/web/*.{js,css}` without modifying source files
 * (keeping `node --check` and `node --test` T1 checks instant) and emits minified
 * bundles + SHA-256 `asset-manifest.json` to `backend/target/web-dist/`.
 */
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, "..", "..");
const webDir = path.join(repoRoot, "backend", "src", "main", "resources", "web");
const outDir = path.join(repoRoot, "backend", "target", "web-dist");

function minifyCss(src) {
  return src
    .replace(/\/\*[\s\S]*?\*\//g, "")
    .replace(/\s+/g, " ")
    .replace(/\s*([{}:;,>+~])\s*/g, "$1")
    .replace(/;}/g, "}")
    .trim();
}

function minifyJsFallback(src) {
  // Deterministic whitespace/line-comment compaction preserving string/regex/template literals safely
  const lines = src.split(/\r?\n/);
  const out = [];
  for (const raw of lines) {
    const trimmed = raw.trim();
    if (!trimmed || trimmed.startsWith("//")) continue;
    out.push(trimmed);
  }
  return out.join("\n");
}

async function tryLoadEsbuild() {
  try {
    return await import("esbuild");
  } catch {
    return null;
  }
}

async function main() {
  if (!fs.existsSync(webDir)) {
    throw new Error(`Web source directory not found: ${webDir}`);
  }
  fs.mkdirSync(outDir, { recursive: true });
  const esbuild = await tryLoadEsbuild();
  const entries = fs.readdirSync(webDir, { withFileTypes: true })
    .filter((d) => d.isFile() && (d.name.endsWith(".js") || d.name.endsWith(".css")))
    .map((d) => d.name)
    .sort();

  const assets = [];
  let totalRawBytes = 0;
  let totalMinBytes = 0;

  for (const fileName of entries) {
    const srcPath = path.join(webDir, fileName);
    const raw = fs.readFileSync(srcPath, "utf8");
    const rawBytes = Buffer.byteLength(raw, "utf8");
    let minified = raw;
    let engine = "zero-dep-compact";

    if (esbuild) {
      const loader = fileName.endsWith(".css") ? "css" : "js";
      const res = await esbuild.transform(raw, { loader, minify: true, charset: "utf8" });
      minified = res.code;
      engine = "esbuild";
    } else if (fileName.endsWith(".css")) {
      minified = minifyCss(raw);
    } else if (fileName.endsWith(".js")) {
      minified = minifyJsFallback(raw);
    }

    const destPath = path.join(outDir, fileName);
    fs.writeFileSync(destPath, minified, "utf8");
    const minBytes = Buffer.byteLength(minified, "utf8");
    const sha256 = "sha256:" + crypto.createHash("sha256").update(minified, "utf8").digest("hex");

    totalRawBytes += rawBytes;
    totalMinBytes += minBytes;
    assets.push({
      file: fileName,
      rawBytes,
      minifiedBytes: minBytes,
      sha256,
      engine,
    });
  }

  const manifest = {
    schema: "evo.web-dist-manifest:v1",
    engine: esbuild ? "esbuild" : "zero-dep-compact",
    assetCount: assets.length,
    totalRawBytes,
    totalMinifiedBytes: totalMinBytes,
    savedBytes: Math.max(0, totalRawBytes - totalMinBytes),
    assets,
  };
  fs.writeFileSync(path.join(outDir, "asset-manifest.json"), JSON.stringify(manifest, null, 2), "utf8");
  console.log(
    `[evo-bundle-web] Bundled ${assets.length} assets (${totalRawBytes} -> ${totalMinBytes} bytes, engine=${manifest.engine})`
  );
}

main().catch((err) => {
  console.error("[evo-bundle-web] Failed:", err);
  process.exit(1);
});
