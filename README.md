# Telemote

Universal smart TV remote: native iOS app first (Swift 6 + SwiftUI), Android later, backend on
Railway (Fastify + Postgres), purchases through RevenueCat, sign-in codes through Resend.

- Spec: [TV_Remote_Claude_Code_Prompt.md](TV_Remote_Claude_Code_Prompt.md), amended by
  [docs/adr/0001-scope-amendments.md](docs/adr/0001-scope-amendments.md)
- Plan and status: [docs/PLAN.md](docs/PLAN.md)
- Working rules for Claude Code: [CLAUDE.md](CLAUDE.md)
- Backend API: [docs/API.md](docs/API.md)

## Layout

```
ios/        Xcode project (Telemote.xcodeproj), app sources (App/), tests, local Swift packages (Packages/)
backend/    Railway API service (Fastify, TypeScript, Postgres)
shared/     i18n sources, design tokens, protocol fixtures (platform-neutral)
tools/      generators (i18n, tokens) and mock TV servers
design/     brand assets (app icon sources)
docs/       plan, ADRs, protocol notes, API, privacy, review notes
```

iOS builds and tests run in GitHub Actions (`.github/workflows/`), because development happens on
Windows.

Telemote is not affiliated with or endorsed by Samsung, LG, Roku, Google, Amazon, Sony, Vizio,
Philips, Panasonic or Hisense. All trademarks belong to their owners.
