// Build-time snapshot of the GitHub data shown on the site (data/feed.json).
// Runs on every Vercel deploy, i.e. on every push to main. No dependency, Node 22+.
// Uses GITHUB_TOKEN if present (never printed). On any error, keeps the previous file and exits 0.
import { writeFile, mkdir } from 'node:fs/promises';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const REPO = 'Skill2Cochon/C.L.O.V.I.S';
const API = `https://api.github.com/repos/${REPO}`;
const OUT = join(dirname(fileURLToPath(import.meta.url)), '..', 'data', 'feed.json');
const headers = { Accept: 'application/vnd.github+json', 'User-Agent': 'clovis-site-build' };
if (process.env.GITHUB_TOKEN) headers.Authorization = `Bearer ${process.env.GITHUB_TOKEN}`;

async function get(path, allow404 = false) {
  const r = await fetch(API + path, { headers, signal: AbortSignal.timeout(15000) });
  if (allow404 && r.status === 404) return null;
  if (!r.ok) throw new Error(`GitHub ${path}: HTTP ${r.status}`);
  return r.json();
}

try {
  const [repo, commits, release, contributors] = await Promise.all([
    get(''), get('/commits?per_page=30'), get('/releases/latest', true), get('/contributors?per_page=24').catch(() => []),
  ]);
  const feed = {
    generatedAt: new Date().toISOString(),
    repo: { stars: repo.stargazers_count, forks: repo.forks_count, issues: repo.open_issues_count, url: repo.html_url },
    release: release ? { tag: release.tag_name, name: release.name || release.tag_name, date: release.published_at, url: release.html_url } : null,
    commits: commits.map((c) => ({
      sha: c.sha, url: c.html_url, message: (c.commit.message || '').split('\n')[0],
      author: c.author ? c.author.login : c.commit.author?.name || 'unknown',
      avatar: c.author ? c.author.avatar_url : '', date: c.commit.author?.date || '',
    })),
    contributors: (contributors || []).filter((p) => p.type !== 'Bot')
      .map((p) => ({ login: p.login, avatar: p.avatar_url, url: p.html_url, contributions: p.contributions })),
  };
  await mkdir(dirname(OUT), { recursive: true });
  await writeFile(OUT, JSON.stringify(feed, null, 2) + '\n', 'utf8');
  console.log(`feed.json: ${feed.commits.length} commits, release ${feed.release?.tag ?? 'none'}`);
} catch (e) {
  console.warn(`feed.json kept as is (${e.message})`);
}
