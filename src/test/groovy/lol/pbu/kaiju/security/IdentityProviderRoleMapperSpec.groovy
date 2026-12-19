package lol.pbu.kaiju.security

import lol.pbu.kaiju.user.UserRole
import spock.lang.Specification
import spock.lang.Unroll

class IdentityProviderRoleMapperSpec extends Specification {

    private static UserRole expectedRoleWhenEnabled(List<String> groups) {
        if (groups == null || groups.isEmpty()) {
            return UserRole.STANDARD_USER
        }
        if (groups.contains(IdentityProviderRoleMapper.GROUP_GLOBAL_ADMINS)) {
            return UserRole.GLOBAL_ADMIN
        }
        if (groups.contains(IdentityProviderRoleMapper.GROUP_REGION_DIRECTORS)) {
            return UserRole.REGION_DIRECTOR
        }
        if (groups.contains(IdentityProviderRoleMapper.GROUP_REGION_AGENTS)) {
            return UserRole.REGION_AGENT
        }
        return UserRole.STANDARD_USER
    }

    @Unroll
    def "resolveRoleFromGroups returns #expectedRole when allowIdpElevatedRoles=#allowElevated and groups=#groups"() {
        given:
        IdentityProviderRoleMapper mapper = new IdentityProviderRoleMapper(allowElevated)

        expect:
        mapper.resolveRoleFromGroups(groups) == expectedRole

        where:
        [allowElevated, groups] << [
                [true, false],
                [
                        null,
                        [],
                        [null, "", "Unknown Group"],
                        [IdentityProviderRoleMapper.GROUP_GLOBAL_ADMINS],
                        [IdentityProviderRoleMapper.GROUP_REGION_DIRECTORS],
                        [IdentityProviderRoleMapper.GROUP_REGION_AGENTS],
                        ["Kaiju Org Admins"],
                        ["Kaiju Org Managers"],
                        ["Kaiju Standard Users"],
                        ["Arbitrary Group"],
                        ["Kaiju Standard Users", IdentityProviderRoleMapper.GROUP_REGION_AGENTS],
                        ["Kaiju Standard Users", IdentityProviderRoleMapper.GROUP_REGION_DIRECTORS],
                        [IdentityProviderRoleMapper.GROUP_REGION_AGENTS, IdentityProviderRoleMapper.GROUP_REGION_DIRECTORS],
                        ["Kaiju Standard Users", IdentityProviderRoleMapper.GROUP_GLOBAL_ADMINS],
                        [IdentityProviderRoleMapper.GROUP_REGION_AGENTS, IdentityProviderRoleMapper.GROUP_GLOBAL_ADMINS],
                        [IdentityProviderRoleMapper.GROUP_REGION_DIRECTORS, IdentityProviderRoleMapper.GROUP_GLOBAL_ADMINS],
                        [IdentityProviderRoleMapper.GROUP_REGION_AGENTS, IdentityProviderRoleMapper.GROUP_REGION_DIRECTORS, IdentityProviderRoleMapper.GROUP_GLOBAL_ADMINS]
                ]
        ].combinations()
        expectedRole = allowElevated ? expectedRoleWhenEnabled(groups) : UserRole.STANDARD_USER
    }

    @Unroll
    def "resolveRoleFromClaims handles allowIdpElevatedRoles=#allowElevated and claims=#claims"() {
        given:
        IdentityProviderRoleMapper mapper = new IdentityProviderRoleMapper(allowElevated)

        expect:
        mapper.resolveRoleFromClaims(claims) == expectedRole

        where:
        [allowElevated, claimCase] << [
                [true, false],
                [
                        [claims: null, role: UserRole.STANDARD_USER],
                        [claims: [:], role: UserRole.STANDARD_USER],
                        [claims: [(IdentityProviderRoleMapper.CLAIMS_GROUPS_KEY): [IdentityProviderRoleMapper.GROUP_GLOBAL_ADMINS]], role: UserRole.GLOBAL_ADMIN],
                        [claims: [(IdentityProviderRoleMapper.CLAIMS_GROUPS_KEY): [IdentityProviderRoleMapper.GROUP_REGION_DIRECTORS]], role: UserRole.REGION_DIRECTOR],
                        [claims: [(IdentityProviderRoleMapper.CLAIMS_GROUPS_KEY): "Kaiju Standard Users"], role: UserRole.STANDARD_USER]
                ]
        ].combinations()
        claims = claimCase.claims
        expectedRole = allowElevated ? claimCase.role : UserRole.STANDARD_USER
    }

    @Unroll
    def "resolveRoleFromGroupObject handles allowIdpElevatedRoles=#allowElevated and input=#inputCase.label"() {
        given:
        IdentityProviderRoleMapper mapper = new IdentityProviderRoleMapper(allowElevated)

        expect:
        mapper.resolveRoleFromGroupObject(inputCase.value) == expectedRole

        where:
        [allowElevated, inputCase] << [
                [true, false],
                [
                        [label: "null", value: null, role: UserRole.STANDARD_USER],
                        [label: "global admin string", value: IdentityProviderRoleMapper.GROUP_GLOBAL_ADMINS, role: UserRole.GLOBAL_ADMIN],
                        [label: "director String[]", value: [IdentityProviderRoleMapper.GROUP_REGION_DIRECTORS] as String[], role: UserRole.REGION_DIRECTOR],
                        [label: "agent Object[]", value: [IdentityProviderRoleMapper.GROUP_REGION_AGENTS] as Object[], role: UserRole.REGION_AGENT],
                        [label: "number", value: 12345, role: UserRole.STANDARD_USER],
                        [label: "boolean", value: true, role: UserRole.STANDARD_USER],
                        [label: "list with null and number", value: [null, 999], role: UserRole.STANDARD_USER]
                ]
        ].combinations()
        expectedRole = allowElevated ? inputCase.role : UserRole.STANDARD_USER
    }
}
