package com.microdemo.members.seed;

import com.microdemo.members.crypto.EnvelopeCrypto;
import com.microdemo.members.crypto.PiiData;
import com.microdemo.members.domain.Member;
import com.microdemo.members.repository.MemberRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/**
 * Seeds the demo member linked to Keycloak's member1 user. The seed runs at
 * startup because the PII must be encrypted through Vault Transit rather than
 * hard-coded as plaintext in a Flyway migration.
 */
@Component
public class DemoMemberSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoMemberSeeder.class);
    static final String DEMO_USERNAME = "member1";

    private final MemberRepository members;
    private final EnvelopeCrypto crypto;
    private final Clock clock;
    private final boolean enabled;

    public DemoMemberSeeder(MemberRepository members, EnvelopeCrypto crypto, Clock clock,
                            @Value("${members.seed-demo:true}") boolean enabled) {
        this.members = members;
        this.crypto = crypto;
        this.clock = clock;
        this.enabled = enabled;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!enabled || members.existsByUsername(DEMO_USERNAME)) {
            return;
        }
        try {
            PiiData pii = new PiiData("member1@library.test", "+1-555-0100", "1 Library Lane, Springfield");
            Member member = Member.register(DEMO_USERNAME, "Maya Member", crypto.encrypt(pii), clock.instant());
            members.save(member);
            log.info("Seeded demo member '{}' with Vault-wrapped PII", DEMO_USERNAME);
        } catch (RuntimeException error) {
            log.warn("Skipped demo member seed because PII encryption is unavailable: {}", error.getMessage());
        }
    }
}
