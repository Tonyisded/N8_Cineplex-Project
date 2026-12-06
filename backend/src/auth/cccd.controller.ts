import {
  Body,
  Controller,
  HttpCode,
  Param,
  ParseUUIDPipe,
  Post,
  Req,
  Res,
} from "@nestjs/common";
import { ApiBearerAuth, ApiTags } from "@nestjs/swagger";
import { Throttle } from "@nestjs/throttler";
import type { Request, Response } from "express";
import type { User } from "../generated/prisma/client.js";
import { AuthService } from "./auth.service.js";
import { CccdSessionService } from "./cccd-session.service.js";
import {
  CccdChipVerifyDto,
  CccdFaceVerifyDto,
  CccdPrecheckDto,
  CccdSessionCreateDto,
} from "./dto.js";

@ApiTags("CCCD eKYC")
@ApiBearerAuth()
@Controller("cccd/sessions")
export class CccdController {
  constructor(
    private readonly sessions: CccdSessionService,
    private readonly auth: AuthService,
  ) {}

  private async optionalUser(req: Request): Promise<User | undefined> {
    const match = /^Bearer ([^\s]+)$/i.exec(req.headers.authorization ?? "");
    if (!match) return undefined;
    return this.auth.authenticate(match[1]);
  }

  private setNoStore(res: Response): void {
    res.setHeader("Cache-Control", "no-store");
    res.setHeader("Pragma", "no-cache");
  }

  @Post()
  @HttpCode(201)
  @Throttle({ default: { limit: 6, ttl: 60000 } })
  async create(
    @Req() req: Request,
    @Res({ passthrough: true }) res: Response,
    @Body() body: CccdSessionCreateDto,
  ) {
    this.setNoStore(res);
    const user =
      body.purpose === "PROFILE_VERIFY"
        ? await this.optionalUser(req)
        : undefined;
    return this.sessions.createSession(body.purpose, user);
  }

  @Post(":id/precheck")
  @HttpCode(200)
  @Throttle({ default: { limit: 10, ttl: 60000 } })
  async precheck(
    @Param("id", ParseUUIDPipe) id: string,
    @Req() req: Request,
    @Res({ passthrough: true }) res: Response,
    @Body() body: CccdPrecheckDto,
  ) {
    this.setNoStore(res);
    const user = await this.optionalUser(req);
    return this.sessions.precheck(id, body, user);
  }

  @Post(":id/chip")
  @HttpCode(200)
  @Throttle({ default: { limit: 10, ttl: 60000 } })
  async chip(
    @Param("id", ParseUUIDPipe) id: string,
    @Req() req: Request,
    @Res({ passthrough: true }) res: Response,
    @Body() body: CccdChipVerifyDto,
  ) {
    this.setNoStore(res);
    const user = await this.optionalUser(req);
    return this.sessions.verifyChip(id, body, user);
  }

  @Post(":id/face")
  @HttpCode(200)
  @Throttle({ default: { limit: 10, ttl: 60000 } })
  async face(
    @Param("id", ParseUUIDPipe) id: string,
    @Req() req: Request,
    @Res({ passthrough: true }) res: Response,
    @Body() body: CccdFaceVerifyDto,
  ) {
    this.setNoStore(res);
    const user = await this.optionalUser(req);
    return this.sessions.verifyFace(id, body, user);
  }
}
