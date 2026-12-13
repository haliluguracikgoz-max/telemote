// Keeps pnpm-lock.yaml registry-neutral.
//
// The development machine installs through a corporate npm proxy whose tarball URLs differ from
// the public registry, so pnpm would write those private URLs into the lockfile and CI / Railway
// (which use registry.npmjs.org) could not fetch them. Dropping `tarball` makes pnpm derive the URL
// from whatever registry the current machine is configured with; `integrity` still pins the bytes.
module.exports = {
  hooks: {
    afterAllResolved(lockfile) {
      for (const pkg of Object.values(lockfile.packages ?? {})) {
        const resolution = pkg && pkg.resolution;
        if (resolution && resolution.tarball && resolution.integrity) {
          delete resolution.tarball;
        }
      }
      return lockfile;
    },
  },
};
