<#-- A package from LMS (pkg), as shown in the form, the review and the result. -->
<p>${pkg.name}</p>
<p class="text-sm">
  ${[pkg.formText!"", pkg.strengthText!"", pkg.sizeText]?filter(s -> s?has_content)?join(", ")}
</p>
<p class="text-sm">
  Varenr. ${pkg.packageNumber!"ingen"} · ATC: ${pkg.atcCode!"ingen"}<#if pkg.manufacturer??> · ${pkg.manufacturer}</#if>
</p>
