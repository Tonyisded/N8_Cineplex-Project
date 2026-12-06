import { Module } from "@nestjs/common";
import { AuthService } from "./auth.service.js";
import { AuthController } from "./auth.controller.js";
import { AvatarController, ProfileController } from "./profile.controller.js";
import { AvatarService } from "./avatar.service.js";
import { CccdService } from "./cccd.js";
import { CccdSessionService } from "./cccd-session.service.js";
import { CccdController } from "./cccd.controller.js";
import { EkycFaceClient } from "./ekyc-face.client.js";
import { MailService } from "./mail.service.js";
import { JwtGuard, RoleGuard, VerifiedEmailGuard } from "./guards.js";

@Module({
  controllers: [
    AuthController,
    ProfileController,
    AvatarController,
    CccdController,
  ],
  providers: [
    AuthService,
    CccdService,
    CccdSessionService,
    EkycFaceClient,
    MailService,
    AvatarService,
    JwtGuard,
    RoleGuard,
    VerifiedEmailGuard,
  ],
  exports: [
    AuthService,
    CccdService,
    CccdSessionService,
    EkycFaceClient,
    MailService,
    JwtGuard,
    RoleGuard,
    VerifiedEmailGuard,
  ],
})
export class AuthModule {}
