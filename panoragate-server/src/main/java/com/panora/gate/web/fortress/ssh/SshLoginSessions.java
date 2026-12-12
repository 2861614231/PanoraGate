package com.panora.gate.web.fortress.ssh;

import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.common.constant.CacheConstants;
import com.panora.gate.common.core.domain.model.LoginUser;
import com.panora.gate.common.core.redis.RedisCache;
import java.time.Clock;
import org.springframework.stereotype.Component;

@Component
public class SshLoginSessions {
    private final RedisCache redis;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired
    public SshLoginSessions(RedisCache redis) { this(redis,Clock.systemUTC()); }
    SshLoginSessions(RedisCache redis,Clock clock) { this.redis=redis; this.clock=clock; }
    /** Looks up the server session UUID; the browser never supplies this value to SSH APIs. */
    public LoginUser require(String loginKey,Long userId) {
        if(loginKey==null || loginKey.isBlank() || userId==null) throw FortressException.denied();
        LoginUser current=redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+loginKey);
        if(current==null || !userId.equals(current.getUserId()) || !loginKey.equals(current.getToken())
                || current.getExpireTime()==null || current.getExpireTime()<=clock.millis() || current.getUser()==null
                || !"0".equals(current.getUser().getStatus()) || !"0".equals(current.getUser().getDelFlag())
                || current.getPermissions()==null || !(current.getPermissions().contains("*:*:*") || current.getPermissions().contains("fortress:target:list")))
            throw FortressException.denied();
        return current;
    }
}
