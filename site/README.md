# Clovis – Public Site

This is the static website for Clovis (Clever Little Open Valet In your Smartphone), an open-source voice assistant for Android 11+ arm64.

## Structure

- `index.html` – single-page site
- `css/site.css` – styles
- `js/site.js` – client-side logic (fetch GitHub API, render feed, mascot interactions)
- `js/mascot.js` – animated mascot (do not modify)
- `data/feed.json` – cached GitHub feed (generated at build time)
- `scripts/build-feed.mjs` – Node 22 script to build `data/feed.json`
- `vercel.json` – Vercel configuration

## Deployment (Vercel)

1. Create a new Vercel project linked to the GitHub repository.
2. Set **Root Directory** to `site`.
3. Vercel will run `node scripts/build-feed.mjs` on every deploy (every push to `main`).
4. The browser also fetches the GitHub API directly for live updates.

## Optional: Deploy Hook on Releases

You can add a Vercel **Deploy Hook** and trigger it from a GitHub Actions workflow when a new release is published:

```yaml
# .github/workflows/release-deploy.yml
on:
  release:
    types: [published]
jobs:
  trigger-deploy:
    runs-on: ubuntu-latest
    steps:
      - run: curl -X POST ${{ secrets.VERCEL_DEPLOY_HOOK }}
```

This ensures the feed is regenerated immediately when a release is created.

## Development

Open `index.html` in a browser. No build step required.

## License

Apache 2.0