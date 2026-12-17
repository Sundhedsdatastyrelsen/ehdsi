<#-- The outcome of registering a dispensation, swapped into #dispensation. -->
<#if state == "SUBMITTED">
  <h2 class="text-xl">Udleveringen er registreret</h2>
  <div>
    <h3 class="font-bold">Udleveret: ${quantity} pakning(er)</h3>
    <#include "package.ftlh">
  </div>
  <#if simulated>
    <p class="bg-amber-50 border border-amber-400 p-3 text-sm">
      Demo: udleveringen er gemt i portalen, men ikke sendt til det ordinerende land.
    </p>
  </#if>
  <p><a href="/dispensations/${id?url}/cda" target="_blank" class="underline">Vis eDispensation-dokumentet (CDA)</a></p>
<#elseif state == "REJECTED">
  <h2 class="text-xl">Udleveringen blev afvist</h2>
  <p class="text-red-500">${reason!"Det ordinerende land afviste udleveringen."}</p>
  <p>Udleveringen er ikke registreret.</p>
  <div>
    <button
      type="button"
      class="grey-button"
      hx-get="${base}?fragment=dispensation&amp;${documentQuery}&amp;${packageQuery}&amp;quantity=${quantity}"
      hx-target="#dispensation"
    >
      Tilbage
    </button>
  </div>
<#elseif state == "UNKNOWN">
  <h2 class="text-xl">Udleveringens status er ukendt</h2>
  <p class="text-red-500">${reason!"Der kom intet svar fra det ordinerende land."}</p>
  <p>
    Det ordinerende land har måske registreret udleveringen. Send den ikke igen. Hent patientens recepter på ny, og se
    om recepten stadig kan udleveres.
  </p>
<#else>
  <h2 class="text-xl">Udleveringen er ved at blive registreret</h2>
  <p>Vent et øjeblik, og genindlæs siden.</p>
</#if>
