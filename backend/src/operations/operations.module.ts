import { Module } from "@nestjs/common";
import { AuthModule } from "../auth/auth.module.js";
import { PaymentsModule } from "../payments/payments.module.js";
import { NotificationsModule } from "../notifications/notifications.module.js";
import { OperationsService } from "./operations.service.js";
import { OperationsAdminService } from "./admin.service.js";
import { SupportService } from "./support.service.js";
import { SupportNotifications } from "./support-notifications.js";
import { SupportGateway } from "./support.gateway.js";
import {
  ComboImageController,
  OperationsAdminController,
  OperationsController,
  SupportController,
} from "./operations.controller.js";

@Module({
  imports: [AuthModule, PaymentsModule, NotificationsModule],
  providers: [
    OperationsService,
    OperationsAdminService,
    SupportService,
    SupportNotifications,
    SupportGateway,
  ],
  controllers: [
    OperationsController,
    OperationsAdminController,
    SupportController,
    ComboImageController,
  ],
})
export class OperationsModule {}
