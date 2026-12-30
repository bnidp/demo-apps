package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
)

// product is an entry of the file that PRODUCTS_FILE names. Its text is in deploy/values.yaml.
type product struct {
	ID         string `json:"id"`
	Name       string `json:"name"`
	PriceCents int    `json:"price_cents"`
}

type products []product

func readProducts(get lookup) (products, error) {
	text, err := setting(get, "PRODUCTS")
	if err != nil {
		return nil, err
	}
	goods, err := parseProducts(text)
	if err != nil {
		return nil, fmt.Errorf("PRODUCTS is invalid: %w", err)
	}
	return goods, nil
}

func parseProducts(text string) (products, error) {
	decoder := json.NewDecoder(bytes.NewBufferString(text))
	decoder.DisallowUnknownFields()
	var goods products
	if err := decoder.Decode(&goods); err != nil {
		return nil, err
	}
	if len(goods) == 0 {
		return nil, errors.New("there is no product")
	}
	seen := map[string]bool{}
	for _, p := range goods {
		if p.ID == "" || p.Name == "" || p.PriceCents <= 0 || seen[p.ID] {
			return nil, fmt.Errorf("product %q needs an id of its own, a name and a price", p.ID)
		}
		seen[p.ID] = true
	}
	return goods, nil
}

func (goods products) priceOf(id string) (int, bool) {
	for _, p := range goods {
		if p.ID == id {
			return p.PriceCents, true
		}
	}
	return 0, false
}

func (goods products) list(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, r, http.StatusOK, map[string]products{"products": goods})
}

// More of one product than this is a mistake, and the total stays a number that fits.
const maxQuantity = 100

type basket struct {
	Items []struct {
		ProductID string `json:"product_id"`
		Quantity  int    `json:"quantity"`
	} `json:"items"`
}

// quote answers what a basket costs.
func (goods products) quote(w http.ResponseWriter, r *http.Request) {
	var input basket
	if !readJSON(w, r, &input) {
		return
	}
	total := 0
	for _, item := range input.Items {
		price, known := goods.priceOf(item.ProductID)
		if !known || item.Quantity < 1 || item.Quantity > maxQuantity {
			writeJSON(w, r, http.StatusUnprocessableEntity, problem{Error: "an item has an unknown product or a wrong quantity"})
			return
		}
		total += price * item.Quantity
	}
	writeJSON(w, r, http.StatusOK, map[string]int{"total_cents": total})
}
