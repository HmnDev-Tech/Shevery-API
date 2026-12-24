const fs = require('node:fs');
const path = require('node:path');
const { execFileSync } = require('node:child_process');

const projects = ['aidl', 'shared', 'api', 'provider', 'flow'];
const roots = projects.map(project => `com/hamondev/shevery/api/${project}`);

function run(command, args, options = {}) {
  execFileSync(command, args, { stdio: 'inherit', ...options });
}

function publishTo(repository, version) {
  run('./gradlew', [
    '--configure-on-demand',
    ...(repository === 'LocalRepo' ? [':api:testDebugUnitTest', ':provider:testDebugUnitTest', ':flow:testDebugUnitTest'] : []),
    ...projects.map((project) => `:${project}:publishAllPublicationsTo${repository}Repository`),
    `-PpublishVersion=${version}`
  ]);
}

function versionParts(version) {
  const match = /^(\d+)\.(\d+)\.(\d+)(?:-[0-9A-Za-z.-]+)?$/.exec(version);
  if (!match) throw new Error(`Unsupported release version: ${version}`);
  return match.slice(1).map(Number);
}

const file = 'manifest.gradle';
const fields = ['major', 'minor', 'patch'];

function manifestParts(manifest) {
  return fields.map((field) => {
    const match = new RegExp(`\\bapi_version_${field}\\s*=\\s*(\\d+)\\b`).exec(manifest);
    if (!match) throw new Error(`Missing api_version_${field} in ${file}`);
    return Number(match[1]);
  });
}

function updateManifest(version, stable) {
  let manifest = fs.readFileSync(file, 'utf8');
  const current = manifestParts(manifest);
  const next = versionParts(version);
  for (let i = 0; i < fields.length; i++) {
    if (next[i] > current[i]) break;
    if (next[i] < current[i]) {
      throw new Error(`Refusing to release ${version} below the version in ${file}`);
    }
  }
  if (stable) {
    fields.forEach((field, i) => {
      manifest = manifest.replace(
        new RegExp(`(\\bapi_version_${field}\\s*=\\s*)\\d+\\b`),
        `$1${next[i]}`
      );
    });
    fs.writeFileSync(file, manifest);
  }
}

exports.verifyConditions = async () => {
  const repository = process.env.MAVEN_REPOSITORY_DIR;
  if (!repository || !path.isAbsolute(repository)) {
    throw new Error('MAVEN_REPOSITORY_DIR must be an absolute path to the Maven branch checkout');
  }
  const root = execFileSync('git', ['-C', repository, 'rev-parse', '--show-toplevel'], { encoding: 'utf8' }).trim();
  if (root !== fs.realpathSync(repository) || root === fs.realpathSync('.')) {
    throw new Error('Expected a separate Maven checkout');
  }
  if (execFileSync('git', ['-C', repository, 'status', '--porcelain']).length) {
    throw new Error('Expected a clean Maven checkout');
  }
  try {
    execFileSync('git', ['describe', '--tags', '--match', 'v[0-9]*', '--abbrev=0'], {
      stdio: 'pipe'
    });
  } catch (error) {
    throw new Error('No reachable version tag found. Import or create the last published vX.Y.Z tag before releasing.', { cause: error });
  }
};

exports.prepare = async (pluginConfig, { nextRelease, branch }) => {
  const { version } = nextRelease;
  stageAndVerify(version, branch.name === 'main');
};

function stageAndVerify(version, stable) {
  const repository = process.env.MAVEN_REPOSITORY_DIR;
  if (!repository || !path.isAbsolute(repository)) {
    throw new Error('MAVEN_REPOSITORY_DIR must be an absolute path');
  }
  for (const root of roots) {
    if (fs.existsSync(path.join(repository, root, version))) {
      throw new Error(`Refusing to overwrite ${root}/${version}. Check all release destinations before retrying.`);
    }
  }
  updateManifest(version, stable);
  publishTo('LocalRepo', version);
  run('python3', ['.github/scripts/verify_maven.py', repository, version]);
  run('./gradlew', ['-p', '.github/scripts/consumer', `-PsdkRepo=${repository}`,
    `-PsdkVersion=${version}`, 'assembleRelease']);
}

// CI validation deliberately has no publication or Git step.
if (require.main === module) {
  const version = manifestParts(fs.readFileSync(file, 'utf8')).join('.');
  stageAndVerify(`${version}-local.1`, false);
}

exports.publish = async (pluginConfig, { nextRelease }) => {
  publishTo('GitHubPackages', nextRelease.version);
  const repository = process.env.MAVEN_REPOSITORY_DIR;
  const paths = roots.flatMap(root => [`${root}/${nextRelease.version}`, `${root}/maven-metadata.xml*`]);
  run('git', ['-C', repository, 'add', '--', ...paths]);
  run('git', ['-C', repository, 'commit', '-m', `Publish ${nextRelease.version}`]);
  run('git', ['-C', repository, 'push', 'origin', 'HEAD:maven']);
};
