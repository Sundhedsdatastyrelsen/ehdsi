<#-- The review of a validated dispensation (a draft), swapped into #dispensation. Nothing is registered until the
     pharmacist confirms. -->
<h2 class="text-xl">Kontrollér udleveringen</h2>

<div>
  <h3 class="font-bold">Ordineret</h3>
  <p>${rx.productName!"Ukendt lægemiddel"}</p>
  <p class="text-sm">
    ${[rx.formName!"", rx.strength!"", rx.packageSize!""]?filter(s -> s?has_content)?join(", ")}
  </p>
  <p class="text-sm">
    <#if rx.numberOfPackages??>${rx.numberOfPackages} pakning(er) ·</#if>
    ATC: ${rx.atcCode!"ingen"}
  </p>
</div>

<div>
  <h3 class="font-bold">Udleveres: ${quantity} pakning(er)</h3>
  <#include "package.ftlh">
  <#if typedQuery??>
    <button
      type="button"
      class="underline text-xs cursor-pointer"
      hx-get="${base}?fragment=dispensation&amp;${documentQuery}&amp;${typedQuery}&amp;quantity=${quantity}"
      hx-target="#dispensation"
    >
      Ret pakningen manuelt
    </button>
  </#if>
</div>

<#if confirm || notes?has_content>
  <div class="bg-amber-50 border border-amber-400 p-3 flex flex-col gap-2">
    <#list confirmations as c><p>${c}</p></#list>
    <#list notes as n><p>${n}</p></#list>
    <#if confirm>
      <p>Du har bekræftet, at det udleverede lægemiddel svarer til det ordinerede.</p>
    </#if>
  </div>
</#if>

<p class="text-sm">Udleveringen afslutter recepten i det ordinerende land.</p>

<div class="flex justify-between items-center">
  <button
    type="button"
    class="grey-button"
    hx-get="${base}?fragment=dispensation&amp;${documentQuery}&amp;${packageQuery}&amp;quantity=${quantity}"
    hx-target="#dispensation"
  >
    Tilbage
  </button>
  <#-- The button is disabled while the request runs. A second submit is harmless anyway, see Dispensations.submit. -->
  <form hx-post="${base}?fragment=dispensation-submit&amp;draft=${draftId?url}&amp;${documentQuery}" hx-target="#dispensation" hx-disable="find button">
    <button type="submit" class="blue-button">Registrér udlevering</button>
  </form>
</div>
