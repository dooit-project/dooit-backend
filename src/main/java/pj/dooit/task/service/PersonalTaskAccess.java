package pj.dooit.task.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import pj.dooit.Constant;
import pj.dooit.auth.exception.GuestSessionExpiredException;
import pj.dooit.auth.service.CurrentUserService;
import pj.dooit.user.domain.AccountType;
import pj.dooit.user.domain.User;
import pj.dooit.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
public class PersonalTaskAccess {
    private final CurrentUserService currentUserService;
    private final UserRepository users;
    private final EntityManager entityManager;
    private final TransactionTemplate transactions;

    public <T> T withOwner(Jwt jwt, Function<User, T> action) {
        User owner = verifiedOwner(jwt);
        if (owner.getAccountType() == AccountType.REGISTERED) {
            return action.apply(owner);
        }

        // 승격도 같은 행을 잠근다. 게스트의 마지막 조회와 DTO 구성까지 한 트랜잭션에 둔다.
        Long id = owner.getId();
        return transactions.execute(status -> {
            User guest = users.findWithLockById(id).orElseThrow(GuestSessionExpiredException::new);
            entityManager.refresh(guest, LockModeType.PESSIMISTIC_WRITE);
            if (!id.equals(guest.getId()) || guest.getAccountType() != AccountType.GUEST) {
                throw invalidSession();
            }
            if (guest.getMergedIntoUserId() != null || guest.getGuestExpiresAt() == null
                    || !guest.getGuestExpiresAt().isAfter(LocalDateTime.now(Constant.ZONE))) {
                throw new GuestSessionExpiredException();
            }
            return action.apply(guest);
        });
    }

    public Long registeredOwnerId(Jwt jwt) {
        User owner = verifiedOwner(jwt);
        if (owner.getAccountType() != AccountType.REGISTERED) {
            throw new AccessDeniedException("등록 계정이 필요합니다.");
        }
        return owner.getId();
    }

    private User verifiedOwner(Jwt jwt) {
        if (jwt == null || !(jwt.getClaims().get("accountType") instanceof String type)
                || !(jwt.getClaims().get("sub") instanceof String subject)) {
            throw invalidSession();
        }
        User owner = currentUserService.requireUser(jwt);
        if (!subject.equals(String.valueOf(owner.getId())) || !type.equals(owner.getAccountType().name())) {
            throw invalidSession();
        }
        return owner;
    }

    private AuthenticationCredentialsNotFoundException invalidSession() {
        return new AuthenticationCredentialsNotFoundException("인증 정보가 올바르지 않습니다.");
    }
}
