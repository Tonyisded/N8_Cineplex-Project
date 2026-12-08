import { Transform } from "class-transformer";
import { ApiProperty } from "@nestjs/swagger";
import {
  IsBoolean,
  IsEmail,
  IsIn,
  IsOptional,
  IsString,
  IsUUID,
  Length,
  Matches,
} from "class-validator";
import { SupportType } from "../generated/prisma/client.js";

const trim = ({ value }: { value: unknown }) =>
  typeof value === "string" ? value.trim() : value;

export class OrderSearchDto {
  @ApiProperty({
    maxLength: 254,
    description: "Exact booking code, order ID, payment reference or email",
  })
  @Transform(trim)
  @IsString()
  @Length(1, 254)
  q!: string;
}

export class ScanDto {
  @ApiProperty({
    maxLength: 220,
    description: "Signed payload displayed on the issued ticket",
  })
  @IsString()
  @Length(1, 220)
  payload!: string;
}

export class ComboStatusDto {
  @ApiProperty({ enum: ["AVAILABLE", "UNAVAILABLE"] })
  @IsIn(["AVAILABLE", "UNAVAILABLE"])
  status!: "AVAILABLE" | "UNAVAILABLE";
}

export class ComboPriceDto {
  @ApiProperty({ pattern: "^\\d{1,14}$", example: "120000" })
  @Matches(/^\d{1,14}$/)
  price!: string;
}

export class CreateStaffDto {
  @ApiProperty({ minLength: 1, maxLength: 100 })
  @Transform(trim)
  @IsString()
  @Length(1, 100)
  fullName!: string;

  @ApiProperty({ format: "email", maxLength: 254 })
  @Transform(trim)
  @IsEmail()
  @Length(3, 254)
  email!: string;
}

export class StaffStatusDto {
  @ApiProperty()
  @IsBoolean()
  isActive!: boolean;
}

export class MessageDto {
  @ApiProperty({ format: "uuid" })
  @IsUUID("4")
  requestId!: string;

  @ApiProperty({ minLength: 1, maxLength: 2000 })
  @Transform(trim)
  @IsString()
  @Length(1, 2000)
  message!: string;

  @ApiProperty({
    required: false,
    description: "Internal Staff <-> Admin note (hidden from customers)",
  })
  @IsOptional()
  @IsBoolean()
  isInternal?: boolean;
}

export class CreateSupportDto extends MessageDto {
  @ApiProperty({ format: "uuid" })
  @IsUUID()
  orderId!: string;

  @ApiProperty({ enum: SupportType })
  @IsIn(Object.values(SupportType))
  type!: SupportType;
}

export class FoundItemDto extends MessageDto {
  @ApiProperty({ format: "uuid" })
  @IsUUID()
  showtimeId!: string;

  @ApiProperty({ maxLength: 32 })
  @Transform(trim)
  @IsString()
  @Length(1, 32)
  seatCode!: string;
}

export class SupportActionDto {
  @ApiProperty({
    enum: ["CLAIM", "ESCALATE", "RETURN_TO_STAFF", "RESOLVE", "CLOSE"],
  })
  @IsIn(["CLAIM", "ESCALATE", "RETURN_TO_STAFF", "RESOLVE", "CLOSE"])
  action!: "CLAIM" | "ESCALATE" | "RETURN_TO_STAFF" | "RESOLVE" | "CLOSE";
}

export class DashboardQuery {
  @ApiProperty({ enum: ["1", "7", "30"] })
  @IsIn(["1", "7", "30"])
  days!: "1" | "7" | "30";
}
