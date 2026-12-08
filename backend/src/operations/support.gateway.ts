import { Injectable } from "@nestjs/common";
import {
  ConnectedSocket,
  MessageBody,
  SubscribeMessage,
  WebSocketGateway,
  WebSocketServer,
  type OnGatewayInit,
} from "@nestjs/websockets";
import type { Namespace, Socket } from "socket.io";
import { AuthService } from "../auth/auth.service.js";
import type {
  Role,
  SupportStatus,
  SupportType,
} from "../generated/prisma/client.js";
import { PrismaService } from "../prisma.service.js";
import {
  isFinancialSupportType,
  supportScopeForRole,
} from "./support-scope.js";

const UUID_RE =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export type SupportSocketMessagePayload = {
  id: string;
  authorRole: Role | null;
  body: string;
  createdAt: string;
  isInternal: boolean;
};

export type SupportBroadcastTarget = {
  requestId: string;
  ownerUserId: string;
  type: SupportType;
  status: SupportStatus;
  adminQueue: boolean;
  assigneeId: string | null;
  updatedAt: string;
};

@Injectable()
@WebSocketGateway({
  namespace: "/support",
  path: "/socket.io/",
  maxHttpBufferSize: 4096,
})
export class SupportGateway implements OnGatewayInit {
  @WebSocketServer() server?: Namespace;

  constructor(
    private readonly auth: AuthService,
    private readonly prisma: PrismaService,
  ) {}

  afterInit(server: Namespace) {
    server.use(async (socket, next) => {
      try {
        const token = socket.handshake.auth?.token;
        if (typeof token !== "string") throw new Error();
        const user = await this.auth.authenticate(token);
        if (!["CUSTOMER", "STAFF", "ADMIN"].includes(user.role))
          throw new Error();
        socket.data.userId = user.id;
        socket.data.role = user.role;
        const payload = JSON.parse(
          Buffer.from(token.split(".")[1], "base64url").toString(),
        );
        const timer = setTimeout(
          () => socket.disconnect(true),
          Math.max(0, payload.exp * 1000 - Date.now()),
        );
        timer.unref();
        socket.once("disconnect", () => clearTimeout(timer));
        if (user.role === "CUSTOMER") {
          await socket.join(`support:user:${user.id}`);
        } else if (user.role === "STAFF") {
          await socket.join("support:staff");
        } else if (user.role === "ADMIN") {
          await socket.join("support:admin");
        }
        next();
      } catch {
        next(new Error("AUTH_REQUIRED"));
      }
    });
  }

  @SubscribeMessage("JOIN_SUPPORT")
  async join(@ConnectedSocket() socket: Socket, @MessageBody() rawId: unknown) {
    const requestId = typeof rawId === "string" ? rawId.trim() : "";
    if (!UUID_RE.test(requestId)) return { joined: false };
    const userId = socket.data.userId as string | undefined;
    const role = socket.data.role as Role | undefined;
    if (!userId || !role) return { joined: false };

    const allowed = await this.prisma.supportRequest.findFirst({
      where: {
        id: requestId,
        ...supportScopeForRole(userId, role),
      },
      select: { id: true },
    });
    if (!allowed) return { joined: false };

    for (const room of socket.rooms) {
      if (room.startsWith("support:thread:")) await socket.leave(room);
    }
    await socket.join(`support:thread:${requestId}`);
    if (role !== "CUSTOMER") {
      await socket.join(`support:thread:${requestId}:internal`);
    }
    return { joined: true, requestId };
  }

  @SubscribeMessage("LEAVE_SUPPORT")
  async leave(
    @ConnectedSocket() socket: Socket,
    @MessageBody() rawId: unknown,
  ) {
    const requestId = typeof rawId === "string" ? rawId.trim() : "";
    if (UUID_RE.test(requestId)) {
      await socket.leave(`support:thread:${requestId}`);
      await socket.leave(`support:thread:${requestId}:internal`);
    }
    return { left: true };
  }

  publishMessage(
    target: SupportBroadcastTarget,
    message: SupportSocketMessagePayload,
  ) {
    if (!this.server) return;
    const payload = {
      requestId: target.requestId,
      status: target.status,
      adminQueue: target.adminQueue,
      assigneeId: target.assigneeId,
      updatedAt: target.updatedAt,
      message,
    };
    if (message.isInternal) {
      // Strictly never emit internal messages to customer thread or user rooms.
      const rooms = new Set<string>([
        `support:thread:${target.requestId}:internal`,
      ]);
      if (target.type !== "SERVICE_FEEDBACK") rooms.add("support:staff");
      if (target.adminQueue || isFinancialSupportType(target.type))
        rooms.add("support:admin");
      this.server.to([...rooms]).emit("SUPPORT_MESSAGE", payload);
      return;
    }
    const rooms = new Set<string>([
      `support:thread:${target.requestId}`,
      `support:user:${target.ownerUserId}`,
    ]);
    if (target.type !== "SERVICE_FEEDBACK") rooms.add("support:staff");
    if (target.adminQueue || isFinancialSupportType(target.type))
      rooms.add("support:admin");
    this.server.to([...rooms]).emit("SUPPORT_MESSAGE", payload);
  }

  publishUpdate(target: SupportBroadcastTarget, reason: string) {
    if (!this.server) return;
    const payload = {
      requestId: target.requestId,
      type: target.type,
      status: target.status,
      adminQueue: target.adminQueue,
      assigneeId: target.assigneeId,
      updatedAt: target.updatedAt,
      reason,
    };
    const rooms = new Set<string>([
      `support:thread:${target.requestId}`,
      `support:user:${target.ownerUserId}`,
    ]);
    if (target.type !== "SERVICE_FEEDBACK") rooms.add("support:staff");
    if (target.adminQueue || isFinancialSupportType(target.type))
      rooms.add("support:admin");
    this.server.to([...rooms]).emit("SUPPORT_UPDATED", payload);
  }
}
