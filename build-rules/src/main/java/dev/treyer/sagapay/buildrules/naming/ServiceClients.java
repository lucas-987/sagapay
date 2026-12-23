package dev.treyer.sagapay.buildrules.naming;

import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;

import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What another service's contract lends to the names of the port that calls it. Such a port is
 * implemented in {@code adapter.out.<service>.grpc}: its methods are named after the RPCs that
 * adapter calls, and its name and exceptions may start with the service's name.
 */
final class ServiceClients {

    private static final String GENERATED_SERVICE = "Grpc";

    private final String basePackage;

    ServiceClients(String basePackage) {
        this.basePackage = basePackage;
    }

    Set<String> servicesImplementing(JavaClass port) {
        return clientsOf(port).flatMap(this::serviceCalledBy).collect(Collectors.toSet());
    }

    Set<String> servicesThrowing(JavaClass exception) {
        return exception.getConstructorCallsToSelf().stream()
                .map(JavaAccess::getOriginOwner)
                .flatMap(this::serviceCalledBy)
                .collect(Collectors.toSet());
    }

    Set<String> rpcNamesCalledFor(JavaClass port) {
        return clientsOf(port)
                .flatMap(client -> client.getCodeUnitAccessesFromSelf().stream())
                .filter(access -> isStub(access.getTargetOwner()))
                // A stub also inherits the methods that configure a call, which are no RPC.
                .filter(access -> access.getTargetOwner().getMethods().stream()
                        .anyMatch(method -> method.getName().equals(access.getName())))
                .map(JavaAccess::getName)
                .collect(Collectors.toSet());
    }

    private Stream<JavaClass> clientsOf(JavaClass port) {
        return port.getAllSubclasses().stream()
                .filter(implementer -> serviceCalledBy(implementer).findAny().isPresent());
    }

    private Stream<String> serviceCalledBy(JavaClass type) {
        return Layer.of(basePackage, type.getPackageName()).calledService().map(TypeNames::capitalize).stream();
    }

    private static boolean isStub(JavaClass type) {
        return type.getEnclosingClass()
                .filter(service -> service.getSimpleName().endsWith(GENERATED_SERVICE))
                .isPresent();
    }
}
