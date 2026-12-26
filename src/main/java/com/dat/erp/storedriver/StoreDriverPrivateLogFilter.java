package com.dat.erp.storedriver;

import org.slf4j.Marker;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;

/**
 * JDBC errors can include a rejected row's values (email, name, hash). Keep
 * exactly these private operations safe without changing normal HR log behavior.
 * The controller emits bounded outcome codes; service aspect redacts exceptions.
 */
public final class StoreDriverPrivateLogFilter extends TurboFilter {
    @Override
    public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] params, Throwable t) {
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        boolean managerRequest = false;
        if (attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet) {
            var request = servlet.getRequest();
            String path = request.getRequestURI().substring(request.getContextPath().length());
            managerRequest = path.startsWith("/internal/v1/store-managers/") || path.startsWith("/api/store-manager/")
                    || path.equals("/internal/v1/store-customer-accounts/credentials");
        }
        if (!StoreDriverAuditScope.isActive() && !managerRequest) return FilterReply.NEUTRAL;
        String name = logger.getName();
        if (name.startsWith("org.hibernate.engine.jdbc.spi.SqlExceptionHelper")
                || name.startsWith("org.hibernate.orm.jdbc.bind")
                || name.startsWith("org.hibernate.orm.jdbc.extract")
                || name.startsWith("org.hibernate.type.descriptor.sql")
                || name.startsWith("org.springframework.jdbc.core")) return FilterReply.DENY;
        return FilterReply.NEUTRAL;
    }
}
