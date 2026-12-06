import { appVersionMiddleware } from "./app-release.js";
import "reflect-metadata";
import process from "node:process";
import { BadRequestException, Logger, ValidationPipe } from "@nestjs/common";
import { ConfigService } from "@nestjs/config";
import { NestFactory } from "@nestjs/core";
import type { NestExpressApplication } from "@nestjs/platform-express";
import { DocumentBuilder, SwaggerModule } from "@nestjs/swagger";
import { AppModule } from "./app.module.js";

let app: NestExpressApplication | undefined;
try {
  app = await NestFactory.create<NestExpressApplication>(AppModule, {
    abortOnError: false,
  });
  app.useBodyParser("json", { limit: "3mb" });
  app.useBodyParser("urlencoded", { extended: true, limit: "256kb" });
  app.enableShutdownHooks();
  app.setGlobalPrefix("api/v1");
  app.useGlobalPipes(
    new ValidationPipe({
      transform: true,
      whitelist: true,
      forbidNonWhitelisted: true,
      validationError: { target: false, value: false },
      exceptionFactory: (errors) =>
        new BadRequestException({
          code: "VALIDATION_ERROR",
          message: "Dữ liệu không hợp lệ.",
          fieldErrors: Object.fromEntries(
            errors.map((e) => [
              e.property,
              Object.values(e.constraints ?? {}).join("; "),
            ]),
          ),
        }),
    }),
  );
  const document = SwaggerModule.createDocument(
    app,
    new DocumentBuilder()
      .setTitle("N8 Cineplex API")
      .setVersion("0.1.0")
      .addGlobalParameters({
        name: "X-App-Version-Code",
        in: "header",
        required: false,
        schema: { type: "integer", example: 7 },
        description:
          "Required for app APIs when minimum Android version is enabled",
      })
      .addBearerAuth()
      .build(),
  );
  SwaggerModule.setup("api/docs", app, document, {
    jsonDocumentUrl: "api/docs-json",
  });
  const config = app.get(ConfigService);
  app.use("/api/v1", appVersionMiddleware(config));
  if (config.get<boolean>("TRUST_PROXY"))
    app.getHttpAdapter().getInstance().set("trust proxy", 1);
  await app.listen(
    config.getOrThrow<number>("PORT"),
    config.getOrThrow<string>("HOST"),
  );
} catch (error) {
  if (app) await app.close();
  Logger.error(
    error instanceof Error ? error.message : "Application startup failed",
    undefined,
    "Bootstrap",
  );
  process.exitCode = 1;
}
