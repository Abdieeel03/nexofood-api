package lat.nexofood.api.modules.catalog.web.mapper;

import lat.nexofood.api.modules.catalog.application.service.ProductPricingService;
import lat.nexofood.api.modules.catalog.application.service.TaxCalculationService;
import lat.nexofood.api.modules.catalog.domain.Category;
import lat.nexofood.api.modules.catalog.domain.Product;
import lat.nexofood.api.modules.catalog.domain.ProductPrice;
import lat.nexofood.api.modules.catalog.domain.Tax;
import lat.nexofood.api.modules.catalog.web.dto.request.ProductPriceRequest;
import lat.nexofood.api.modules.catalog.web.dto.request.ProductRequest;
import lat.nexofood.api.modules.catalog.web.dto.response.ProductPriceResponse;
import lat.nexofood.api.modules.catalog.web.dto.response.ProductResponse;
import lat.nexofood.api.modules.store.domain.Tenant;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Component
public class ProductMapper {

    private static final BigDecimal ONE_HUNDRED = new BigDecimal("100");

    private final ProductPriceMapper productPriceMapper;
    private final ProductPricingService pricingService;
    private final TaxCalculationService taxCalculationService;

    @Autowired
    public ProductMapper(
            ProductPriceMapper productPriceMapper,
            ProductPricingService pricingService,
            TaxCalculationService taxCalculationService
    ) {
        this.productPriceMapper = productPriceMapper;
        this.pricingService = pricingService;
        this.taxCalculationService = taxCalculationService;
    }

    public ProductMapper(
            ProductPriceMapper productPriceMapper,
            ProductPricingService pricingService
    ) {
        this(productPriceMapper, pricingService, new TaxCalculationService());
    }

    public ProductResponse toResponse(Product product) {
        if (product == null) {
            return null;
        }

        List<ProductPriceResponse> prices = product.getPrices() != null
                ? product.getPrices().stream().map(productPriceMapper::toResponse).toList()
                : Collections.emptyList();

        BigDecimal effectivePrice = pricingService.calculateCurrentPrice(product);
        BigDecimal cost = product.getCost() != null
                ? product.getCost().setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal netPrice = taxCalculationService.calculate(effectivePrice, product.getTax(), 1)
                .baseUnitPrice();
        BigDecimal margin = netPrice.subtract(cost).setScale(2, RoundingMode.HALF_UP);
        BigDecimal marginPercentage = netPrice.compareTo(BigDecimal.ZERO) > 0
                ? margin.multiply(ONE_HUNDRED).divide(netPrice, 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        return ProductResponse.builder()
                .id(product.getId())
                .tenantId(product.getTenant() != null ? product.getTenant().getId() : null)
                .categoryId(product.getCategory() != null ? product.getCategory().getId() : null)
                .categoryName(product.getCategory() != null ? product.getCategory().getName() : null)
                .taxId(product.getTax() != null ? product.getTax().getId() : null)
                .taxName(product.getTax() != null ? product.getTax().getName() : null)
                .taxRate(product.getTax() != null ? product.getTax().getRate() : null)
                .taxInclusive(product.getTax() != null ? product.getTax().getIsInclusive() : null)
                .name(product.getName())
                .description(product.getDescription())
                .price(effectivePrice)
                .basePrice(pricingService.getBasePrice(product))
                .cost(cost)
                .margin(margin)
                .marginPercentage(marginPercentage)
                .prices(prices)
                .imageUrl(product.getImageUrl())
                .stock(product.getStock() != null ? product.getStock() : 0)
                .isAvailable(product.getIsAvailable())
                .createdAt(product.getCreatedAt())
                .updatedAt(product.getUpdatedAt())
                .build();
    }

    public Product toEntity(ProductRequest request, Tenant tenant, Category category) {
        return toEntity(request, tenant, category, null);
    }

    public Product toEntity(ProductRequest request, Tenant tenant, Category category, Tax tax) {
        if (request == null) {
            return null;
        }

        Product product = Product.builder()
                .tenant(tenant)
                .category(category)
                .tax(tax)
                .name(request.name())
                .description(request.description())
                .imageUrl(request.imageUrl())
                .cost(request.cost() != null
                        ? request.cost().setScale(2, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP))
                .stock(request.stock() != null ? request.stock() : 0)
                .isAvailable(request.isAvailable() != null ? request.isAvailable() : true)
                .prices(new ArrayList<>())
                .build();

        if (request.price() != null) {
            ProductPrice basePrice = ProductPrice.builder()
                    .product(product)
                    .name("Precio Base")
                    .price(request.price())
                    .isBase(true)
                    .priority(0)
                    .isActive(true)
                    .build();
            product.getPrices().add(basePrice);
        }

        if (request.prices() != null) {
            for (ProductPriceRequest priceRequest : request.prices()) {
                ProductPrice priceEntity = productPriceMapper.toEntity(priceRequest, product);
                product.getPrices().add(priceEntity);
            }
        }

        return product;
    }
}
