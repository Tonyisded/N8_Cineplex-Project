import { EventEmitter } from "node:events";
import { Injectable } from "@nestjs/common";

const ORDER_FINANCIAL_SETTLED = "order_financial_settled";

@Injectable()
export class PaymentLifecycleEvents {
  private readonly emitter = new EventEmitter();

  emitOrderFinancialSettled(orderId: string) {
    this.emitter.emit(ORDER_FINANCIAL_SETTLED, orderId);
  }

  onOrderFinancialSettled(listener: (orderId: string) => void): () => void {
    this.emitter.on(ORDER_FINANCIAL_SETTLED, listener);
    return () => {
      this.emitter.off(ORDER_FINANCIAL_SETTLED, listener);
    };
  }
}
