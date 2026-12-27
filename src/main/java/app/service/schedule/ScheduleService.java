package app.service.schedule;

import app.service.cache.CacheService;
import app.service.max.MaxService;
import app.service.portfolio.TeacherPortfolioService;
import app.service.persistence.SchedulePersistenceService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class ScheduleService {

    private final SchedulePersistenceService schedulePersistenceService;
    private final CacheService cacheService;
    private final MaxService maxService;
    private final TeacherPortfolioService portfolioService;

    @Autowired
    public ScheduleService(SchedulePersistenceService schedulePersistenceService, CacheService cacheService,
                           MaxService maxService, TeacherPortfolioService portfolioService) {
        this.schedulePersistenceService = schedulePersistenceService;
        this.cacheService = cacheService;
        this.maxService = maxService;
        this.portfolioService = portfolioService;
    }

    // По умолчанию запуск только через API. Для автосбора задайте cron в окружении сервера.
    @Scheduled(cron = "${schedule.sync.portfolios.cron:-}", zone = "Europe/Moscow")
    public void loadAndPersistPortfolios() {
        portfolioService.loadAndPersistPortfolios();
    }

    // ночь 00:00 с воскресенье на понедельник
    @Scheduled(cron = "0 0 0 * * 1", zone = "Europe/Moscow")
    public void swapWeekParity() {
        schedulePersistenceService.swapWeek();
        cacheService.clearAllCaches();
    }

    // один раз в 08:00 кроме воскресенья
    @Scheduled(cron = "${schedule.sync.groups.cron:0 0 8 * * 1-6}", zone = "Europe/Moscow")
    public void loadAndPersistGroups() {
        maxService.loadAndPersistGroups();
    }

    // одна группа за тик: каждую минуту с 8 до 19 кроме воскресенья.
    // Дефолт продублирован здесь, потому что application.properties на прод не деплоится.
    @Scheduled(cron = "${schedule.sync.schedule.cron:0 * 8-19 * * 1-6}", zone = "Europe/Moscow")
    public void loadAndPersistSchedule() {
        maxService.loadAndPersistSchedule();
    }

}
