import { appendFileSync } from "node:fs";

export function success(_, { nextRelease }) {
  appendFileSync(process.env.GITHUB_OUTPUT, `version=${nextRelease.version}\n`);
}
