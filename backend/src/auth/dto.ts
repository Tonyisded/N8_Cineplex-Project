import { Transform } from "class-transformer";
import {
  Equals,
  IsEmail,
  IsIn,
  IsOptional,
  IsString,
  Length,
  Matches,
  MaxLength,
} from "class-validator";
import { ApiProperty, ApiPropertyOptional } from "@nestjs/swagger";

const email = () =>
  Transform(({ value }) =>
    typeof value === "string" ? value.trim().toLowerCase() : value,
  );

export class CccdSessionCreateDto {
  @ApiProperty({ enum: ["SIGNUP", "PROFILE_VERIFY"] })
  @IsIn(["SIGNUP", "PROFILE_VERIFY"])
  purpose!: "SIGNUP" | "PROFILE_VERIFY";
}

export class CccdPrecheckDto {
  @ApiProperty({ description: "12-digit Vietnamese CCCD number" })
  @IsString()
  @Matches(/^\d{12}$/)
  id12!: string;

  @ApiProperty({ description: "Birth date YYYY-MM-DD" })
  @IsString()
  @Matches(/^\d{4}-\d{2}-\d{2}$/)
  birthDate!: string;

  @ApiProperty({ description: "Expiry date YYYY-MM-DD" })
  @IsString()
  @Matches(/^\d{4}-\d{2}-\d{2}$/)
  expiryDate!: string;

  @ApiProperty({ enum: ["M", "F"] })
  @IsIn(["M", "F"])
  sex!: "M" | "F";
}

export class CccdChipVerifyDto {
  @ApiProperty({ description: "Base64-encoded raw EF.DG1 binary" })
  @IsString()
  @Length(80, 512)
  dg1!: string;

  @ApiProperty({ description: "Base64-encoded raw EF.DG2 binary" })
  @IsString()
  @Length(64, 700000)
  dg2!: string;

  @ApiProperty({ description: "Base64-encoded raw EF.SOD binary" })
  @IsString()
  @Length(256, 24576)
  sod!: string;

  @ApiPropertyOptional({ description: "Optional Base64-encoded raw EF.DG13" })
  @IsOptional()
  @IsString()
  @Length(16, 24576)
  dg13?: string;

  @ApiPropertyOptional({
    description:
      "Base64-encoded raw EF.DG15 (required whenever EF.SOD includes DG15)",
  })
  @IsOptional()
  @IsString()
  @Length(32, 8192)
  dg15?: string;

  @ApiPropertyOptional({
    description:
      "Base64-encoded Active Authentication signature on server chipChallenge",
  })
  @IsOptional()
  @IsString()
  @Length(32, 2048)
  aaSignature?: string;

  @ApiProperty({
    description:
      "Base64-encoded JPEG portrait cropped from the CCCD front photo",
  })
  @IsString()
  @Length(64, 1400000)
  frontFaceCrop!: string;
}

export class CccdFaceVerifyDto {
  @ApiProperty({
    description: "Base64-encoded neutral front-camera selfie JPEG",
  })
  @IsString()
  @Length(64, 2100000)
  selfie!: string;

  @ApiProperty({
    description:
      "Base64-encoded liveness challenge frame JPEG captured during head/expression action",
  })
  @IsString()
  @Length(64, 2100000)
  challengeFrame!: string;
}

export class CccdVerificationDto {
  @ApiProperty({
    description:
      "Single-use signed JWT returned by POST /api/v1/cccd/sessions/:id/face",
  })
  @IsString()
  @Length(32, 4096)
  cccdVerificationToken!: string;
}

export class EmailDto {
  @ApiProperty() @email() @IsEmail() @MaxLength(254) email!: string;
}

export class RegisterDto extends EmailDto {
  @ApiProperty()
  @Transform(({ value }) => (typeof value === "string" ? value.trim() : value))
  @IsString()
  @Length(1, 100)
  fullName!: string;
  @ApiProperty({ minLength: 8, maxLength: 128 })
  @IsString()
  @Length(8, 128)
  password!: string;
  @ApiProperty() @Equals(true) consent!: boolean;
  @ApiPropertyOptional({
    description:
      "Optional single-use verification token from the 4-step CCCD eKYC flow (Option B: users may defer and only book P-rated movies until verified via POST /me/cccd-verify)",
  })
  @IsOptional()
  @IsString()
  @Length(32, 4096)
  cccdVerificationToken?: string;
}

export class LoginDto extends EmailDto {
  @ApiProperty() @IsString() @Length(1, 128) password!: string;
  @ApiProperty({ enum: ["CUSTOMER", "STAFF"] })
  @IsIn(["CUSTOMER", "STAFF"])
  portal!: "CUSTOMER" | "STAFF";
}

export class TokenDto {
  @ApiProperty() @IsString() @Length(1, 4096) token!: string;
}

export class RefreshDto {
  @ApiProperty() @IsString() @Length(1, 4096) refreshToken!: string;
}

export class GoogleDto {
  @ApiProperty() @IsString() @Length(1, 8192) idToken!: string;
}

export class ResetDto extends TokenDto {
  @ApiProperty() @IsString() @Length(8, 128) newPassword!: string;
}

export class PasswordDto {
  @ApiProperty() @IsString() @Length(1, 128) currentPassword!: string;
  @ApiProperty() @IsString() @Length(8, 128) newPassword!: string;
}

export class ProfileDto {
  @ApiProperty()
  @Transform(({ value }) => (typeof value === "string" ? value.trim() : value))
  @IsString()
  @Length(1, 100)
  fullName!: string;
}

export class ChangeEmailDto {
  @ApiProperty() @email() @IsEmail() @MaxLength(254) newEmail!: string;
  @ApiPropertyOptional()
  @IsOptional()
  @IsString()
  @Length(1, 128)
  currentPassword?: string;
  @ApiPropertyOptional()
  @IsOptional()
  @IsString()
  @Length(1, 8192)
  idToken?: string;
}
