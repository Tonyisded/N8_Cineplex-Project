import { Module } from "@nestjs/common";
import { AuthModule } from "../auth/auth.module.js";
import { CombosController } from "./combos.controller.js";
import { CatalogController } from "./catalog.controller.js";
import { RecommendationsController } from "./recommendations.controller.js";
import { ShowtimesController } from "./showtimes.controller.js";

@Module({
  imports: [AuthModule],
  controllers: [
    CatalogController,
    RecommendationsController,
    ShowtimesController,
    CombosController,
  ],
})
export class CatalogModule {}
