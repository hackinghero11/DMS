package com.dms.identity.infrastructure;

import java.net.URI;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import com.dms.identity.application.AccountLinks;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class AccountMail {
    private final SecureRandom random = new SecureRandom();
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final JavaMailSender sender;
    private final String origin;
    private final String from;

    AccountMail(org.springframework.core.env.Environment environment, JdbcClient jdbc, TransactionTemplate transactions, JavaMailSender sender,
                @Value("${DMS_PUBLIC_ORIGIN:http://127.0.0.1:5173}") String origin,
                @Value("${DMS_MAIL_FROM:folio@localhost.test}") String from) {
        URI uri = URI.create(origin);
        if (uri.getHost()==null || uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null
                || !uri.getPath().isEmpty() || !("https".equals(uri.getScheme()) ||
                (!environment.matchesProfiles("prod") && "http".equals(uri.getScheme()) && ("127.0.0.1".equals(uri.getHost()) || "localhost".equals(uri.getHost()))))) {
            throw new IllegalArgumentException("Configure an HTTPS public origin or local loopback origin");
        }
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.sender = sender;
        this.origin = origin;
        this.from = from;
    }

    @Scheduled(fixedDelayString="${dms.mail.interval:2000}")
    void deliver() {
        for (int i=0; i<10; i++) {
            var processed = transactions.execute(tx -> jdbc.sql("""
                    SELECT l.user_id, l.purpose, u.email FROM dms.account_links l JOIN dms.users u ON u.id=l.user_id
                    WHERE u.enabled AND l.deliver_after<=now() AND l.requested_at>now()-interval '24 hours'
                    ORDER BY l.deliver_after LIMIT 1 FOR UPDATE OF l SKIP LOCKED
                    """).query((rs,n) -> new Job(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3)))
                    .optional().map(job -> { send(job); return true; }).orElse(false));
            if (!Boolean.TRUE.equals(processed)) return;
        }
    }

    private void send(Job job) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        boolean verify = job.purpose().equals("VERIFY");
        var mail = new SimpleMailMessage();
        mail.setFrom(from);
        mail.setTo(job.email());
        mail.setSubject(verify ? "Verify your Folio email" : "Reset your Folio password");
        String path = verify ? "/verify-email" : "/reset-password";
        mail.setText((verify ? "Verify your email using your registration password" : "Choose a new password")
                + " within " + (verify ? "24 hours" : "30 minutes") + ":\n\n" + origin + path + "#" + token
                + "\n\nIf you did not request this, you can ignore this message.");
        try {
            sender.send(mail);
        } catch (MailException ex) {
            LoggerFactory.getLogger(AccountMail.class).warn("Account email delivery deferred");
            jdbc.sql("UPDATE dms.account_links SET deliver_after=now()+interval '1 minute' WHERE user_id=:id AND purpose=:purpose")
                    .param("id",job.id()).param("purpose",job.purpose()).update();
            return;
        }
        jdbc.sql("""
                UPDATE dms.account_links SET deliver_after=NULL, token_hash=:hash,
                expires_at=now()+ CASE WHEN purpose='VERIFY' THEN interval '24 hours' ELSE interval '30 minutes' END
                WHERE user_id=:id AND purpose=:purpose
                """).param("hash",AccountLinks.digest(token)).param("id",job.id()).param("purpose",job.purpose()).update();
    }

    private record Job(UUID id, String purpose, String email) { }
}
