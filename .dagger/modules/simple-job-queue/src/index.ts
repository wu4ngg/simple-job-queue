import { dag, Workspace, Directory, Container, object, func, File, Service, check, Secret, Platform, CacheSharingMode } from "@dagger.io/dagger"

const JDK_IMAGE = "eclipse-temurin:21.0.13_9-jdk-noble"
const JRE_IMAGE = "eclipse-temurin:21.0.13_9-jre-noble"
const POSTGRES_IMAGE = "postgres:17.12"
const CURL_IMAGE = "curlimages/curl:8.23.0"
const GHCR_REPO = "ghcr.io/wu4ngg/simple-job-queue"
const PLATFORMS = ["linux/amd64", "linux/arm64"] as Platform[]
@object()
export class SimpleJobQueue {
  source: Directory

  constructor(
    ws: Workspace,
  ) {
    this.source = ws.directory("/", {
      exclude: ["**/node_modules", "**/.git", "**/dist", "**/.dagger", "build", ".gradle", ".kotlin", ".idea", "CLAUDE.md"],
    })
  }

  private gradle(): Container {
    return dag
      .container()
      .from(JDK_IMAGE)
      .withMountedCache("/root/.gradle", dag.cacheVolume("gradle-home"), { sharing: CacheSharingMode.Locked })
      .withDirectory("/src", this.source)
      .withWorkdir("/src")
  }

  private postgres(): Service {
    return dag
      .container()
      .from(POSTGRES_IMAGE)
      .withEnvVariable("POSTGRES_DB", "test")
      .withEnvVariable("POSTGRES_USER", "test")
      .withEnvVariable("POSTGRES_PASSWORD", "test")
      .withExposedPort(5432)
      .asService()
  }

  @func()
  @check()
  async test(): Promise<void> {
    await this.gradle()
      .withServiceBinding("db", this.postgres())
      .withEnvVariable("TEST_DB_URL", "jdbc:postgresql://db:5432/test")
      .withEnvVariable("TEST_DB_USER", "test")
      .withEnvVariable("TEST_DB_PASSWORD", "test")
      .withExec(["sh", "./gradlew", "test", "--no-daemon"])
      .sync()
  }

  @func()
  build(): File {
    return this.gradle()
        .withExec(["sh", "./gradlew", "assemble", "--no-daemon"])
        .file("build/libs/simple-job-queue-all.jar")
  }

  @func()
  image(platform?: Platform): Container {
    return dag
      .container({platform: platform})
      .from(JRE_IMAGE)
      .withFile("/app/app.jar", this.build())
      .withUser("10001:10001")
      .withEntrypoint(["java", "-jar", "/app/app.jar"])
      .withExposedPort(8080)
  }

  @func()
  app(): Service {
    return this.image()
      .withServiceBinding("db", this.postgres())
      .withEnvVariable("DATABASE_URL", "jdbc:postgresql://db:5432/test")
      .withEnvVariable("DATABASE_USER", "test")
      .withEnvVariable("DATABASE_PASSWORD", "test")
      .asService({ useEntrypoint: true })
  }

  @func()
  @check()
  async smoke(): Promise<void> {
    await dag.container()
      .from(CURL_IMAGE)
      .withServiceBinding("app", this.app())
      .withExec(["curl", "-fsS", "http://app:8080/"])
      .sync()
  }

  @func()
  async publish(tag: string, username: string, token: Secret): Promise<string> {
    if (!/^[0-9a-f]{7,40}$/.test(tag)) {
      throw new Error(`tag must be a commit SHA (7–40 hex chars), got: ${tag}`)
    }
    const variants = PLATFORMS.map((pl) => this.image(pl))
    return await dag.container()
      .withRegistryAuth("ghcr.io", username, token)
      .publish(`${GHCR_REPO}:${tag}`, {platformVariants: variants})
  }
}
