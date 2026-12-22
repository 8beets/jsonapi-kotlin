import { appendFileSync } from "node:fs";
import semanticRelease from "semantic-release";

const result = await semanticRelease();
if (result?.nextRelease) {
  appendFileSync(process.env.GITHUB_OUTPUT, `version=${result.nextRelease.version}\n`);
}
