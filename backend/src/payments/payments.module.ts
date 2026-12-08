import { ProviderGovernor } from "./provider-governor.js";
import { Module } from "@nestjs/common";
import { AuthModule } from "../auth/auth.module.js";
import { BookingModule } from "../booking/booking.module.js";
import { PayosAdapter } from "./payos.adapter.js";
import { PaymentLifecycleEvents } from "./payment-events.js";
import { PaymentsService } from "./payments.service.js";
import {
  OrderPaymentsController,
  TicketsController,
  PayosWebhookController,
  PaymentIssuesController,
} from "./payments.controller.js";
@Module({
  imports: [AuthModule, BookingModule],
  controllers: [
    OrderPaymentsController,
    TicketsController,
    PayosWebhookController,
    PaymentIssuesController,
  ],
  providers: [
    ProviderGovernor,
    PayosAdapter,
    PaymentLifecycleEvents,
    PaymentsService,
  ],
  exports: [PaymentsService, PaymentLifecycleEvents],
})
export class PaymentsModule {}
