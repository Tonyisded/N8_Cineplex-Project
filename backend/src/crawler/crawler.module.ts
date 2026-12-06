import { Module } from "@nestjs/common";
import { CrawlerImportService } from "./crawler-import.service.js";
import { CrawlerJob } from "./crawler.job.js";
import { CrawlerService } from "./crawler.service.js";
import { MomoReviewsService } from "./momo-reviews.service.js";
import { ReviewsImportService } from "./reviews-import.service.js";

@Module({
  providers: [
    CrawlerService,
    CrawlerImportService,
    MomoReviewsService,
    ReviewsImportService,
    CrawlerJob,
  ],
})
export class CrawlerModule {}
