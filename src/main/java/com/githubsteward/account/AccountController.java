package com.githubsteward.account;

import com.githubsteward.web.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/account")
public class AccountController {
    private final JdbcTemplate db;
    private final boolean multi;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();

    AccountController(JdbcTemplate db, @Value("${steward.multi-user:true}") boolean multi) {
        this.db = db;
        this.multi = multi;
    }

    record Credentials(@NotNull @Pattern(regexp = "[\\p{L}\\p{N}_.-]{3,48}") String username,
                       @NotNull @Size(min = 10, max = 128) String password) {}
    record Identity(boolean multiUser, String username) {}
    record Account(long id, String name, String salt, String hash) {}

    private static String random(int size) {
        byte[] bytes = new byte[size];
        RANDOM.nextBytes(bytes);
        return HEX.formatHex(bytes);
    }

    private static byte[] derive(String password, String salt) {
        var spec = new PBEKeySpec(password.toCharArray(), HEX.parseHex(salt), 600000, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException(error);
        } finally {
            spec.clearPassword();
        }
    }

    private static String digest(String token) {
        try {
            return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException(error);
        }
    }

    static String token(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        return header != null && header.startsWith("Bearer ") ? header.substring(7) : "";
    }

    Account resolve(String token) {
        if (!multi) return new Account(0, null, null, null);
        if (token.isBlank()) return null;
        return db.query("""
                SELECT a.id,a.username FROM steward_accounts a JOIN steward_sessions s ON a.id=s.account_id
                WHERE a.enabled=TRUE AND s.digest=? AND s.expires_at>CURRENT_TIMESTAMP
                """, (rs, i) -> new Account(rs.getLong(1),rs.getString(2),null,null), digest(token))
                .stream().findFirst().orElse(null);
    }

    @GetMapping
    Identity status(HttpServletRequest request) {
        var account = resolve(token(request));
        return new Identity(multi, account == null ? null : account.name());
    }

    @PostMapping("/register")
    Map<String,String> register(@Valid @RequestBody Credentials input) {
        requireMulti();
        String salt = random(16);
        try {
            db.update("INSERT INTO steward_accounts(username,salt,password_hash) VALUES(?,?,?)",
                    input.username().toLowerCase(Locale.ROOT), salt, HEX.formatHex(derive(input.password(),salt)));
        } catch (DuplicateKeyException duplicate) {
            throw new ApiException(HttpStatus.CONFLICT, "NAME_TAKEN", "用户名已被使用");
        }
        return login(input);
    }

    @PostMapping("/login")
    Map<String,String> login(@Valid @RequestBody Credentials input) {
        requireMulti();
        var account = db.query("SELECT id,username,salt,password_hash FROM steward_accounts WHERE username=? AND enabled=TRUE",
                (rs,i) -> new Account(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4)),
                input.username().toLowerCase(Locale.ROOT)).stream().findFirst().orElse(null);
        if (account == null || !MessageDigest.isEqual(derive(input.password(), account.salt()), HEX.parseHex(account.hash()))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "BAD_LOGIN", "用户名或密码不正确");
        }
        String token = random(32);
        db.update("DELETE FROM steward_sessions WHERE expires_at<=CURRENT_TIMESTAMP");
        db.update("INSERT INTO steward_sessions(digest,account_id,expires_at) VALUES(?,?,?)",
                digest(token), account.id(), Timestamp.from(Instant.now().plus(12, ChronoUnit.HOURS)));
        return Map.of("token", token, "username", account.name());
    }

    @PostMapping("/logout")
    Identity logout(HttpServletRequest request) {
        db.update("DELETE FROM steward_sessions WHERE digest=?", digest(token(request)));
        return new Identity(multi, null);
    }

    private void requireMulti() {
        if (!multi) throw new ApiException(HttpStatus.CONFLICT, "SINGLE_USER", "单机模式未启用账号");
    }
}
