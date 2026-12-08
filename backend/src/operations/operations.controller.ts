import {
  Body,
  Controller,
  Get,
  HttpCode,
  Param,
  ParseUUIDPipe,
  Patch,
  Post,
  Query,
  Req,
  Res,
  UploadedFile,
  UseGuards,
  UseInterceptors,
} from "@nestjs/common";
import { ApiBearerAuth, ApiConsumes, ApiTags } from "@nestjs/swagger";
import { FileInterceptor } from "@nestjs/platform-express";
import { Throttle } from "@nestjs/throttler";
import type { Response } from "express";
import {
  JwtGuard,
  RoleGuard,
  Roles,
  type AuthRequest,
} from "../auth/guards.js";
import { OperationsService } from "./operations.service.js";
import { OperationsAdminService } from "./admin.service.js";
import { SupportService } from "./support.service.js";
import {
  ComboPriceDto,
  ComboStatusDto,
  CreateStaffDto,
  CreateSupportDto,
  DashboardQuery,
  FoundItemDto,
  MessageDto,
  OrderSearchDto,
  ScanDto,
  StaffStatusDto,
  SupportActionDto,
} from "./dto.js";

@ApiTags("Cinema operations")
@ApiBearerAuth()
@UseGuards(JwtGuard, RoleGuard)
@Roles("STAFF", "ADMIN")
@Controller("staff")
export class OperationsController {
  constructor(
    private readonly operations: OperationsService,
    private readonly admin: OperationsAdminService,
    private readonly support: SupportService,
  ) {}

  @Post("orders/search")
  @HttpCode(200)
  @Throttle({ default: { limit: 25, ttl: 60000 } })
  orders(@Body() query: OrderSearchDto, @Req() req: AuthRequest) {
    return this.operations.search(query.q, req.user.role);
  }

  @Post("orders/:id/payment/check")
  @HttpCode(200)
  @Throttle({ default: { limit: 8, ttl: 60000 } })
  check(@Param("id", ParseUUIDPipe) id: string, @Req() req: AuthRequest) {
    return this.operations.check(id, req.user.role);
  }

  @Post("orders/:id/resend-ticket")
  @HttpCode(200)
  @Throttle({ default: { limit: 5, ttl: 60000 } })
  async resend(
    @Param("id", ParseUUIDPipe) id: string,
    @Req() req: AuthRequest,
  ) {
    const result = await this.operations.resend(id);
    await this.support.resolveEmailTicketsForOrder(id, req.user);
    return result;
  }

  @Roles("STAFF")
  @Post("tickets/scan")
  @HttpCode(200)
  scan(@Body() dto: ScanDto, @Req() req: AuthRequest) {
    return this.operations.scan(dto.payload, req.user.id);
  }

  @Patch("combos/:id/status")
  combo(@Param("id", ParseUUIDPipe) id: string, @Body() dto: ComboStatusDto) {
    return this.admin.comboStatus(id, dto.status);
  }

  @Roles("STAFF")
  @Get("lost-items/showtimes")
  showtimes() {
    return this.support.showtimes();
  }

  @Roles("STAFF")
  @Get("lost-items/showtimes/:id/seats")
  seats(@Param("id", ParseUUIDPipe) id: string) {
    return this.support.seats(id);
  }

  @Roles("STAFF")
  @Post("lost-items")
  found(@Body() dto: FoundItemDto, @Req() req: AuthRequest) {
    return this.support.found(dto, req.user);
  }
}

@ApiTags("Support")
@ApiBearerAuth()
@UseGuards(JwtGuard, RoleGuard)
@Roles("CUSTOMER", "STAFF", "ADMIN")
@Controller("support")
export class SupportController {
  constructor(private readonly support: SupportService) {}

  @Get()
  list(@Req() req: AuthRequest) {
    return this.support.list(req.user);
  }

  @Roles("CUSTOMER")
  @Get("orders")
  orders(@Req() req: AuthRequest) {
    return this.support.supportOrders(req.user.id);
  }

  @Roles("CUSTOMER")
  @Get("orders/:id/types")
  types(@Param("id", ParseUUIDPipe) id: string, @Req() req: AuthRequest) {
    return this.support.eligibility(id, req.user.id);
  }

  @Roles("CUSTOMER")
  @Post()
  create(@Body() dto: CreateSupportDto, @Req() req: AuthRequest) {
    return this.support.create(dto, req.user);
  }

  @Get(":id")
  get(@Param("id", ParseUUIDPipe) id: string, @Req() req: AuthRequest) {
    return this.support.get(id, req.user);
  }

  @Post(":id/messages")
  reply(
    @Param("id", ParseUUIDPipe) id: string,
    @Body() dto: MessageDto,
    @Req() req: AuthRequest,
  ) {
    return this.support.reply(id, dto, req.user);
  }

  @Post(":id/action")
  @HttpCode(200)
  action(
    @Param("id", ParseUUIDPipe) id: string,
    @Body() dto: SupportActionDto,
    @Req() req: AuthRequest,
  ) {
    return this.support.action(id, dto, req.user);
  }

  @Roles("STAFF", "ADMIN")
  @Post(":id/resend-ticket")
  @HttpCode(200)
  @Throttle({ default: { limit: 5, ttl: 60000 } })
  resendTicket(
    @Param("id", ParseUUIDPipe) id: string,
    @Req() req: AuthRequest,
  ) {
    return this.support.resendTicket(id, req.user);
  }

  @Roles("STAFF", "ADMIN")
  @Post(":id/check-payment")
  @HttpCode(200)
  @Throttle({ default: { limit: 8, ttl: 60000 } })
  checkPayment(
    @Param("id", ParseUUIDPipe) id: string,
    @Req() req: AuthRequest,
  ) {
    return this.support.checkPayment(id, req.user);
  }
}

@ApiTags("Cinema administration")
@ApiBearerAuth()
@UseGuards(JwtGuard, RoleGuard)
@Roles("ADMIN")
@Controller("admin")
export class OperationsAdminController {
  constructor(private readonly admin: OperationsAdminService) {}

  @Get("staff")
  staff() {
    return this.admin.staff();
  }

  @Post("staff")
  @Throttle({ default: { limit: 5, ttl: 60000 } })
  createStaff(@Body() dto: CreateStaffDto) {
    return this.admin.createStaff(dto);
  }

  @Post("staff/:id/invite")
  @HttpCode(200)
  @Throttle({ default: { limit: 5, ttl: 60000 } })
  invite(@Param("id", ParseUUIDPipe) id: string) {
    return this.admin.invite(id);
  }

  @Patch("staff/:id")
  staffStatus(
    @Param("id", ParseUUIDPipe) id: string,
    @Body() dto: StaffStatusDto,
  ) {
    return this.admin.status(id, dto.isActive);
  }

  @Patch("combos/:id/price")
  price(@Param("id", ParseUUIDPipe) id: string, @Body() dto: ComboPriceDto) {
    return this.admin.comboPrice(id, dto.price);
  }

  @Post("combos/:id/image")
  @ApiConsumes("multipart/form-data")
  @UseInterceptors(
    FileInterceptor("file", {
      limits: { fileSize: 5 * 1024 * 1024, files: 1, fields: 0 },
    }),
  )
  image(
    @Param("id", ParseUUIDPipe) id: string,
    @UploadedFile() file: Express.Multer.File,
  ) {
    return this.admin.comboImage(id, file);
  }

  @Get("dashboard")
  dashboard(@Query() query: DashboardQuery) {
    return this.admin.dashboard(Number(query.days));
  }
}

@Controller("assets/combos")
export class ComboImageController {
  constructor(private readonly admin: OperationsAdminService) {}

  @Get(":id/:name")
  async get(
    @Param("id", ParseUUIDPipe) id: string,
    @Param("name") name: string,
    @Res() res: Response,
  ) {
    const bytes = await this.admin.readImage(id, name);
    res
      .set({
        "X-Content-Type-Options": "nosniff",
        "Cache-Control": "public, max-age=86400",
      })
      .type("image/webp")
      .send(bytes);
  }
}
