<#-- The packages under the search field, swapped into #package-results. Choosing one loads the form with it. -->
<#if results?has_content>
  <#if suggestions>
    <p class="text-sm py-1">Pakninger med samme ATC-kode som det ordinerede:</p>
  </#if>
  <#list results as r>
    <button
      type="button"
      class="text-left p-2 border-t border-gray-300 hover:bg-blue-200 focus:bg-blue-200 cursor-pointer"
      hx-get="${base}?fragment=dispensation&amp;${documentQuery}&amp;package=${r.p.packageNumber?url}"
      hx-target="#dispensation"
    >
      <span class="block">
        ${r.p.name}
        <#if r.atcDiffers>
          <span class="text-xs bg-amber-100 border border-amber-400 px-1">anden ATC-kode</span>
        </#if>
      </span>
      <span class="block text-sm">
        ${[r.p.formText!"", r.p.strengthText!"", r.p.sizeText]?filter(s -> s?has_content)?join(", ")}
      </span>
      <span class="block text-sm">
        Varenr. ${r.p.packageNumber} · ATC: ${r.p.atcCode!"ingen"}<#if r.p.manufacturer??> · ${r.p.manufacturer}</#if>
      </span>
    </button>
  </#list>
  <#if moreResults>
    <p class="text-sm py-1 border-t border-gray-300">Der er flere pakninger. Skriv mere for at indsnævre søgningen.</p>
  </#if>
<#elseif suggestions>
  <p class="text-sm py-1">Ingen pakninger har samme ATC-kode som det ordinerede. Søg efter pakningen.</p>
<#else>
  <p class="text-sm py-1">Ingen pakninger fundet.</p>
</#if>
