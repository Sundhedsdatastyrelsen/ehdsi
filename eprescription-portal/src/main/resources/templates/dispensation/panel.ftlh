<#-- The dispensation form, swapped into #dispensation on the prescription page. Either the package search (no pkg),
     or the chosen package with the number of packages. A typed package (typed) is fields for what LMS would have said.
     htmx attributes aren't inherited, so every element that makes a request names its target. -->
<h2 class="text-xl">Udlevering</h2>

<#if previous?has_content>
  <div>
    <h3 class="font-bold">Udleveringer registreret i portalen</h3>
    <#list previous as d>
      <p class="text-sm">
        ${d.time}: ${d.quantity} x ${d.description}
        <#if d.state??>(${d.state})</#if>
        <a href="/dispensations/${d.id?url}/cda" target="_blank" class="underline">CDA</a>
      </p>
    </#list>
  </div>
</#if>

<div>
  <h3 class="font-bold">Ordineret</h3>
  <p>${rx.productName!"Ukendt lægemiddel"}</p>
  <p class="text-sm">
    ${[rx.formName!"", rx.strength!"", rx.packageSize!""]?filter(s -> s?has_content)?join(", ")}
  </p>
  <p class="text-sm">
    <#if rx.numberOfPackages??>${rx.numberOfPackages} pakning(er) ·</#if>
    ATC: ${rx.atcCode!"ingen"}
    · Substitution: <#if rx.substitutionAllowed>tilladt<#else><strong>ikke tilladt</strong></#if>
  </p>
</div>

<#if errors.form??><p class="text-red-500">${errors.form}</p></#if>

<#if pkg??>
  <form hx-post="${base}?fragment=dispensation-review&amp;${documentQuery}" hx-target="#dispensation" class="flex flex-col gap-4">
    <#if typed>
      <input type="hidden" name="typed" value="true" />
      <#if typedFrom??><input type="hidden" name="typed-from" value="${typedFrom}" /></#if>
      <div class="flex flex-col gap-2">
        <h3 class="font-bold">Udleveres</h3>
        <#macro field name label value="" error="" required=false>
          <div class="flex flex-col gap-1">
            <label for="typed-${name}" class="text-sm">${label}<#if required> *</#if></label>
            <input type="text" class="text-input" id="typed-${name}" name="typed-${name}" value="${value}" autocomplete="off"<#if required> required</#if> />
            <#if error?has_content><p class="text-red-500">${error}</p></#if>
          </div>
        </#macro>
        <@field name="name" label="Navn" value=pkg.name error=errors.typedName!"" required=true />
        <@field name="form" label="Form" value=pkg.formText!"" />
        <@field name="strength" label="Styrke" value=pkg.strengthText!"" />
        <@field name="size" label="Pakningsstørrelse" value=pkg.sizeText />
        <@field name="atc" label="ATC-kode" value=pkg.atcCode!"" />
        <@field name="package-number" label="Varenummer" value=pkg.packageNumber!"" error=errors.typedPackageNumber!"" />
      </div>
    <#else>
      <input type="hidden" name="package" value="${pkg.packageNumber}" />
      <div>
        <h3 class="font-bold">Udleveres</h3>
        <#include "package.ftlh">
        <button type="button" class="block underline text-xs cursor-pointer" hx-get="${base}?fragment=dispensation&amp;${documentQuery}&amp;${typedQuery}" hx-include="#quantity" hx-target="#dispensation">
          Ret pakningen manuelt
        </button>
      </div>
    </#if>

    <div class="flex flex-col gap-1">
      <label for="quantity">Antal pakninger *</label>
      <input
        type="number"
        class="text-input w-24"
        id="quantity"
        name="quantity"
        value="${quantity}"
        min="1"
        max="99"
        required
        autocomplete="off"
      />
      <#if errors.quantity??><p class="text-red-500">${errors.quantity}</p></#if>
    </div>

    <#if confirm>
      <div class="bg-amber-50 border border-amber-400 p-3 flex flex-col gap-2">
        <#list confirmations as c><p>${c}</p></#list>
        <label class="flex gap-2 items-start">
          <input type="checkbox" name="confirm" class="mt-1" />
          <span>Jeg bekræfter, at det udleverede lægemiddel svarer til det ordinerede.</span>
        </label>
        <#if errors.confirm??><p class="text-red-500">${errors.confirm}</p></#if>
      </div>
    </#if>

    <div class="flex justify-between">
      <#-- Back to the search, or to the LMS package that a typed package was typed from -->
      <button
        type="button"
        class="grey-button"
        hx-get="${base}?fragment=dispensation&amp;${documentQuery}<#if typedFrom??>&amp;package=${typedFrom?url}</#if>"
        hx-include="#quantity"
        hx-target="#dispensation"
      >
        Tilbage
      </button>
      <button type="submit" class="blue-button">Fortsæt</button>
    </div>
  </form>
<#else>
  <div class="flex flex-col gap-1">
    <label for="package-search" class="font-bold">Find den pakning, der udleveres</label>
    <input
      type="search"
      class="text-input"
      id="package-search"
      name="q"
      placeholder="Navn, varenummer eller ATC-kode"
      autocomplete="off"
      hx-get="${base}?fragment=dispensation-packages&amp;${documentQuery}"
      hx-trigger="input changed delay:200ms"
      hx-target="#package-results"
      hx-sync="this:replace" <#-- a newer search cancels the one in flight -->
    />
    <#if errors.package??><p class="text-red-500">${errors.package}</p></#if>
  </div>
  <div id="package-results" class="flex flex-col">
    <#include "packages.ftlh">
  </div>
  <button type="button" class="underline text-xs cursor-pointer text-left" hx-get="${base}?fragment=dispensation&amp;${documentQuery}&amp;typed=true" hx-target="#dispensation">
    Indtast pakningen manuelt
  </button>
</#if>
