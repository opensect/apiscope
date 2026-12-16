package com.example.fixtures;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.List;

/**
 * Controller-style fixtures for scanner coverage tests.
 *
 * <p>Deliberately <b>outside</b> {@code com.apiscope.*}: the scanner excludes
 * APIScope's own packages, so fixtures living there would (correctly) never
 * count as host API endpoints. These stand in for a host application's
 * controllers, hence the {@code com.example} package and public handlers.</p>
 */
public final class ScannerStyleFixtures {

    private ScannerStyleFixtures() {}

    public record CreateUser(@NotBlank String name, @Email String email,
                             @Size(max = 50) String bio) {}

    @RestController
    @RequestMapping("/api/users")
    public static class UserController {
        @GetMapping("/{id:\\d+}")
        public String get(@PathVariable long id,
                          @RequestHeader("X-Tenant") String tenant,
                          @CookieValue(value = "session", required = false) String session,
                          @RequestParam(defaultValue = "10") int size) {
            return "";
        }

        @Deprecated
        @PostMapping(consumes = "application/json", produces = "application/json")
        public String create(@RequestBody CreateUser body) {
            return "";
        }

        @PostMapping("/upload")
        public String upload(@RequestParam("file") MultipartFile file) {
            return "";
        }

        @PostMapping("/import")
        public String importData(@RequestPart("metadata") CreateUser metadata,
                                 @RequestPart("file") MultipartFile file) {
            return "";
        }

        @GetMapping("/search")
        public String search(@ModelAttribute CreateUser filter) {
            return "";
        }
    }

    @Controller
    public static class PageController {
        @GetMapping("/page")
        public String page() {
            return "page";
        }

        @GetMapping("/api/page-data")
        @ResponseBody
        public List<String> data() {
            return List.of();
        }
    }

    @Controller
    @ResponseBody
    public static class LegacyApiController {
        @GetMapping("/legacy")
        public String legacy() {
            return "";
        }
    }

    public interface GreetingApi {
        @GetMapping("/api/greeting")
        String greet(@RequestParam("name") String name);
    }

    @RestController
    public static class GreetingController implements GreetingApi {
        @Override
        public String greet(String name) {
            return "";
        }
    }

    public static class BaseController {
        @GetMapping("/api/base")
        public String base() {
            return "";
        }
    }

    @RestController
    public static class ChildController extends BaseController {}

    /** Composed/meta-annotation wrapping a mapping annotation. */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    @RequestMapping(value = "/api/composed", method = RequestMethod.GET)
    public @interface ComposedGet {}

    @RestController
    public static class ComposedController {
        @ComposedGet
        public String composed() {
            return "";
        }
    }

    /** Security-annotated handler + multi-path/multi-method mapping. */
    @RestController
    public static class SecuredController {
        @jakarta.annotation.security.RolesAllowed("ADMIN")
        @RequestMapping(value = {"/api/admin", "/api/manage"},
                method = {RequestMethod.GET, RequestMethod.POST})
        public String admin() {
            return "";
        }
    }
}
