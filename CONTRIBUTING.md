# Contributing to Membrane API Gateway

Thanks for helping! Bug reports, fixes, docs, and features are all welcome.

## Before you start

- **Security issues:** do not open a public issue. See [docs/SECURITY.md](docs/SECURITY.md).
- For larger changes, open an issue first so we can agree on the approach.
- Target `master`. Maintainers take care of backports to maintenance branches.

## Pull requests

- Keep each PR to one concern, and don't reformat unrelated code.
- Bug fixes come with a test that fails without the fix. New features come with tests.
- Changes that users will notice get a release-note fragment in `distribution/release-notes/next/`.
- Follow [docs/CONVENTIONS.md](docs/CONVENTIONS.md).
- Reference the issue: `Closes #123`.
- Use synthetic test data only (`example.com`): no real customer WSDLs, payloads, or names.
- New dependencies must have a license compatible with Apache 2.0.

## Sign your commits (DCO)

By contributing, you certify the [Developer Certificate of Origin](https://developercertificate.org/):
you wrote the change, or otherwise have the right to submit it under the
[Apache License 2.0](LICENSE). Sign off every commit:

```sh
git commit -s
```

This adds `Signed-off-by: Your Name <you@example.com>` to the commit message. Use your real
name. If you used AI tools, you are still responsible for the change and its sign-off.
Forgot to sign off? Run `git rebase --signoff HEAD~N`, where N is the number of your commits,
and force-push.
